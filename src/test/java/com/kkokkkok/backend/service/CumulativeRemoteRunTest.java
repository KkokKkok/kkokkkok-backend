package com.kkokkkok.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kkokkkok.backend.client.AnalysisClient;
import com.kkokkkok.backend.domain.ImageAsset;
import com.kkokkkok.backend.domain.Inspection;
import com.kkokkkok.backend.domain.InspectionSubmission;
import com.kkokkkok.backend.domain.PlaceAssetLink;
import com.kkokkkok.backend.domain.SensitivePlace;
import com.kkokkkok.backend.repository.ImageAssetRepository;
import com.kkokkkok.backend.repository.InspectionRepository;
import com.kkokkkok.backend.repository.PlaceAssetLinkRepository;
import com.kkokkkok.backend.repository.SensitivePlaceRepository;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

/**
 * A cumulative run from end to end inside the backend, with a stub in place of the cumulative score
 * service and of the analysis server. All data here is synthetic.
 */
@SpringBootTest
class CumulativeRemoteRunTest {
    private static final HttpServer SCORE;
    private static volatile int status = 200;
    private static volatile String answer = "{}";
    private static volatile String request = "";

    static {
        try {
            SCORE = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            SCORE.createContext("/api/cumulative", exchange -> {
                request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                byte[] body = answer.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            SCORE.start();
        } catch (Exception failure) { throw new IllegalStateException(failure); }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("cumulative.base-url", () -> "http://127.0.0.1:" + SCORE.getAddress().getPort());
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:cumulative-remote-test;DB_CLOSE_DELAY=-1");
        registry.add("assets.storage-root", () -> "build/cumulative-remote-test-assets");
    }

    @AfterAll static void stop() { SCORE.stop(0); }

    @Autowired CumulativeAnalysisService service;
    @Autowired SensitivePlaceRepository places;
    @Autowired PlaceAssetLinkRepository links;
    @Autowired ImageAssetRepository assets;
    @Autowired InspectionRepository inspections;
    @Autowired AssetStorage storage;

    private UUID photo(UUID placeId, double latitude, double longitude, byte seed) {
        UUID id = UUID.randomUUID();
        String key = storage.save(id, new byte[]{seed, 2, 3}, "image/png");
        assets.save(new ImageAsset(id, "image/png", 3, key, latitude, longitude, null, "exif", List.of("합성"), "original", null, false));
        links.save(new PlaceAssetLink(placeId, id));
        return id;
    }

    private UUID inspected(UUID assetId) {
        UUID id = UUID.randomUUID();
        Inspection inspection = new Inspection(id, "f", assetId, null);
        inspection.update(id, "completed");
        inspections.save(inspection);
        return id;
    }

    @Test void asksTheScoreServiceAndStoresWhatItAnswered() {
        UUID owner = UUID.randomUUID();
        SensitivePlace place = places.save(new SensitivePlace(UUID.randomUUID(), owner, "합성 집", "home", 10.00011, 20.00022, 100));
        UUID first = photo(place.getId(), 10.00031, 20.00047, (byte) 1), second = photo(place.getId(), 10.00033, 20.00049, (byte) 2);
        UUID firstRun = inspected(first), secondRun = inspected(second);

        status = 200;
        answer = """
                {"algorithmVersion":"exposure-score-v4","score":91,"grade":"high","A":0.5,"B":0.82,
                 "sentences":[{"kind":"single","groupId":"P1","text":"'합성 간판' 글자(으)로 장소를 확인할 수 있어요."}],
                 "edits":[{"groupId":"P1","groupName":"합성 간판","label":"'합성 간판' 글자","keys":["text|합성간판"],"photos":2,
                           "SBefore":91,"SAfter":70,"SAfterCross":70,"grade":"high","text":"합성 편집 문장"}],
                 "residual":{"steps":1,"S":70,"SCross":70,"reopened":[],"left":[]},
                 "groups":[{"id":"P1","name":"합성 간판","photoIds":["%s","%s"],"L":1,"unit":"point","unitKo":"지점 하나","k":1,"w":1,"band":"500m",
                            "photos":[{"id":"%s","clues":[{"clueId":"clue-1","key":"text|합성간판","label":"'합성 간판' 글자","text":"합성 간판","s":1,"unit":"point","combination":null}]},
                                      {"id":"%s","clues":[{"clueId":"clue-2","key":"%s|clue-2","label":"시각 단서(gate)","text":null,"s":0.6,"unit":"few","combination":null}]}],
                            "repeat":0.5,"share":1,"analysed":false,"deciding":["'합성 간판' 글자"],"cross":[]}],
                 "excluded":{"noClue":0,"noGps":0,"missing":[],"noGpsIds":[],"notJudged":[]}}
                """.formatted(firstRun, secondRun, firstRun, secondRun, secondRun);

        Map<String, Object> run = service.run(owner, place.getId(), List.of(first, second));

        // What went out: the place, and each photo by its inspection id, in order.
        Map<String, Object> sent = new ObjectMapper().readValue(request, new tools.jackson.core.type.TypeReference<>() {});
        assertEquals(10.00011, ((Map<?, ?>) sent.get("place")).get("lat"));
        List<?> photos = (List<?>) sent.get("photos");
        assertEquals(firstRun.toString(), ((Map<?, ?>) photos.get(0)).get("id"));
        assertEquals(1, ((Map<?, ?>) photos.get(0)).get("index"));
        assertEquals(secondRun.toString(), ((Map<?, ?>) photos.get(1)).get("id"));
        assertEquals(20.00049, ((Map<?, ?>) photos.get(1)).get("lon"));

        // What came back, and what was stored: the service's score, no position.
        assertEquals("exposure-score-v4", run.get("algorithmVersion"));
        assertEquals(91, run.get("score"));
        assertEquals("high", run.get("riskLevel"));
        assertEquals(List.of(first, second), ((Map<?, ?>) ((List<?>) run.get("groups")).get(0)).get("assetIds"));
        // Each cue with its photo; a cue that is not writing is named as its photo's inspection names it.
        assertEquals(List.of(
                Map.of("assetId", first, "inspectionId", firstRun, "cueId", "clue-1", "title", "'합성 간판' 글자", "specificity", 1.0),
                Map.of("assetId", second, "inspectionId", secondRun, "cueId", "clue-2", "title", "합성 검사 제목", "specificity", 0.6)),
                ((Map<?, ?>) ((List<?>) run.get("groups")).get(0)).get("evidence"));
        // Not login mode: no map of where the groups are.
        assertFalse(((Map<?, ?>) ((List<?>) run.get("groups")).get(0)).containsKey("map"));
        Map<String, Object> stored = service.getRun(owner, (UUID) run.get("runId"));
        assertEquals("exposure-score-v4", stored.get("algorithmVersion"));
        assertEquals(1, ((List<?>) stored.get("edits")).size());
        assertEquals(1, ((List<?>) stored.get("reasons")).size());
        String json = new ObjectMapper().writeValueAsString(stored);
        assertFalse(json.contains("10.0001") || json.contains("10.0003") || json.contains("20.0002") || json.contains("20.0004"));
    }

    @Test void calculatesLocallyWhenTheScoreServiceFails() {
        UUID owner = UUID.randomUUID();
        SensitivePlace place = places.save(new SensitivePlace(UUID.randomUUID(), owner, "합성 집", "home", 10.00011, 20.00022, 100));
        UUID asset = photo(place.getId(), 10.00031, 20.00047, (byte) 3);
        inspected(asset);

        status = 500;
        answer = "{\"error\":\"synthetic failure\"}";
        request = "";
        Map<String, Object> run = service.run(owner, place.getId(), List.of(asset));

        assertTrue(request.contains("\"photos\""));
        assertEquals("cumulative-score-v1-provisional", run.get("algorithmVersion"));
        assertFalse(run.containsKey("edits"));
    }

    @TestConfiguration static class Configuration {
        @Bean @Primary AnalysisClient completedAnalysis() {
            return new AnalysisClient() {
                public Map<String, Object> create(InspectionSubmission submission, UUID id) { throw new UnsupportedOperationException(); }
                public Map<String, Object> get(UUID id) {
                    return Map.of("status", "completed", "riskFactors", List.of(Map.of("id", "clue-2", "title", "합성 검사 제목")));
                }
                public void delete(UUID id) {}
            };
        }
    }
}
