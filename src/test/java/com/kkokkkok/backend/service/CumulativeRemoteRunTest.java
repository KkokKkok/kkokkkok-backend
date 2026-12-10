package com.kkokkkok.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kkokkkok.backend.client.AnalysisClient;
import com.kkokkkok.backend.domain.EditRun;
import com.kkokkkok.backend.domain.ImageAsset;
import com.kkokkkok.backend.domain.Inspection;
import com.kkokkkok.backend.domain.InspectionSubmission;
import com.kkokkkok.backend.domain.PlaceAssetLink;
import com.kkokkkok.backend.domain.SensitivePlace;
import com.kkokkkok.backend.repository.EditRunRepository;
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
    @Autowired EditRunRepository edits;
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

    private UUID edited(UUID assetId, UUID inspectionId, List<String> cueIds, boolean completed, boolean mock) throws InterruptedException {
        Thread.sleep(5);    // the newest edit is told by when it was made
        EditRun edit = new EditRun(UUID.randomUUID(), "f", inspectionId, assetId, cueIds);
        if (completed) edit.complete(UUID.randomUUID(), mock, "synthetic", null);
        return edits.save(edit).getEditId();
    }

    @Test void sendsTheCuesAnEditCoveredAndStoresThePersonCheck() throws Exception {
        UUID owner = UUID.randomUUID();
        SensitivePlace place = places.save(new SensitivePlace(UUID.randomUUID(), owner, "합성 집", "home", 10.00011, 20.00022, 100));
        UUID first = photo(place.getId(), 10.00031, 20.00047, (byte) 4), second = photo(place.getId(), 10.00033, 20.00049, (byte) 5);
        UUID firstRun = inspected(first), secondRun = inspected(second);
        // The first photo was edited twice from the inspection that is sent: the newer edit counts. A
        // mock edit, an edit that did not finish and an edit of another inspection of the photo do not.
        edited(first, firstRun, List.of("clue-1"), true, false);
        UUID newest = edited(first, firstRun, List.of("clue-1", "clue-9"), true, false);
        edited(first, firstRun, List.of("clue-5"), true, true);
        edited(first, firstRun, List.of("clue-6"), false, false);
        edited(first, UUID.randomUUID(), List.of("clue-7"), true, false);
        // The second photo has a mock edit only: nothing is sent for it.
        edited(second, secondRun, List.of("clue-2"), true, true);

        status = 200;
        answer = """
                {"algorithmVersion":"exposure-score-v4","score":40,"grade":"caution","A":0.2,"B":0.3,"sentences":[],"edits":[],
                 "residual":{"steps":0,"S":40,"SCross":40,"reopened":[],"left":[]},
                 "groups":[{"id":"P1","name":"합성 장소","photoIds":["%s","%s"],"L":0.6,"k":1,"band":"500m","repeat":0.2,"deciding":[],"cross":[],
                            "photos":[{"id":"%s","clues":[{"clueId":"clue-2","key":"%s|clue-2","label":"시각 단서(gate)","text":null,"s":0.6,"unit":"few","combination":null}]}]}],
                 "personCheck":{"state":"done","version":"person-check-v2","question":2,"questionsMax":3,"verdict":"exposed","reach":"near","asks":1,"found":1,"advice":"remove_photos",
                   "counts":{"photos":2,"records":7,"texts":3,"edited":1,"takenOut":2},
                   "suggestions":[{"why":"named","rank":1,"photoId":"%s","evidenceId":"ev-3","clueIds":["clue-2"],"subject":"gate","aspect":"appearance","text":null,
                                   "risk":"medium","unit":"few","region":false,"action":"remove_photo"}],
                   "photosToRemove":["%s"],"text":"합성 확인 문장","photoIds":["%s","%s"],"excluded":{"far":0}},
                 "excluded":{"noClue":0,"noGps":0,"missing":[],"noGpsIds":[],"notJudged":[]}}
                """.formatted(firstRun, secondRun, secondRun, secondRun, secondRun, secondRun, firstRun, secondRun);

        Map<String, Object> run = service.run(owner, place.getId(), List.of(first, second));

        // What went out: the first photo with the cues its newest real edit covered, the second as before.
        Map<String, Object> sent = new ObjectMapper().readValue(request, new tools.jackson.core.type.TypeReference<>() {});
        List<?> photos = (List<?>) sent.get("photos");
        assertEquals(firstRun.toString(), ((Map<?, ?>) photos.get(0)).get("id"));
        assertEquals(List.of("clue-1", "clue-9"), ((Map<?, ?>) photos.get(0)).get("edited"));
        assertFalse(((Map<?, ?>) photos.get(1)).containsKey("edited"));

        // What came back: photos by their asset ids, the cue as the photo's inspection names it.
        Map<?, ?> check = (Map<?, ?>) run.get("personCheck");
        assertEquals(List.of("done", "exposed", "near", "remove_photos", 2, 3),
                List.of(check.get("status"), check.get("verdict"), check.get("reach"), check.get("advice"), check.get("question"), check.get("questionsMax")));
        assertEquals(List.of(first, second), check.get("assetIds"));
        assertEquals(List.of(second), check.get("assetIdsToRemove"));
        assertEquals(List.of(Map.of("assetId", first, "editId", newest, "cueIds", List.of("clue-1", "clue-9"))), check.get("appliedEdits"));
        Map<?, ?> suggestion = (Map<?, ?>) ((List<?>) check.get("suggestions")).get(0);
        assertEquals(List.of(second, secondRun, "remove_photo", "caution"),
                List.of(suggestion.get("assetId"), suggestion.get("inspectionId"), suggestion.get("action"), suggestion.get("riskLevel")));
        assertEquals(List.of(Map.of("cueId", "clue-2", "title", "합성 검사 제목")), suggestion.get("cues"));

        // The stored run says the same, and still holds no position.
        Map<String, Object> stored = service.getRun(owner, (UUID) run.get("runId"));
        Map<?, ?> kept = (Map<?, ?>) stored.get("personCheck");
        assertEquals("exposed", kept.get("verdict"));
        assertEquals(List.of(first.toString(), second.toString()), kept.get("assetIds"));
        assertEquals(newest.toString(), ((Map<?, ?>) ((List<?>) kept.get("appliedEdits")).get(0)).get("editId"));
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
