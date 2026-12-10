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
import com.kkokkkok.backend.repository.CumulativeRunRepository;
import com.kkokkkok.backend.repository.ImageAssetRepository;
import com.kkokkkok.backend.repository.InspectionRepository;
import com.kkokkkok.backend.repository.PlaceAssetLinkRepository;
import com.kkokkkok.backend.repository.SensitivePlaceRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The provisional calculation's cumulative run in login mode: the group level, the photos to protect
 * first and where each group is. All data here is synthetic.
 */
@SpringBootTest(properties = {"app.auth.enabled=true", "spring.datasource.url=jdbc:h2:mem:cumulative-local-test;DB_CLOSE_DELAY=-1",
        "assets.storage-root=build/cumulative-local-test-assets"})
class CumulativeLocalRunTest {
    private static final Map<UUID, List<Map<String, Object>>> CUES = new ConcurrentHashMap<>();

    @Autowired CumulativeAnalysisService service;
    @Autowired SensitivePlaceRepository places;
    @Autowired PlaceAssetLinkRepository links;
    @Autowired ImageAssetRepository assets;
    @Autowired InspectionRepository inspections;
    @Autowired CumulativeRunRepository runs;
    @Autowired AssetStorage storage;
    private UUID owner;

    @BeforeEach void signIn() {
        owner = UUID.randomUUID();
        var request = new MockHttpServletRequest();
        request.setAttribute(PilotOwnership.ATTRIBUTE, owner);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach void signOut() { RequestContextHolder.resetRequestAttributes(); }

    private static Map<String, Object> cue(String id, String title, String risk, boolean placed) {
        return placed ? Map.of("id", id, "title", title, "modelRisk", risk, "bbox", List.of(0.1, 0.1, 0.2, 0.2))
                : Map.of("id", id, "title", title, "modelRisk", risk);
    }

    /** A cue with the single-photo card wording (riskFactors[].display). */
    private static Map<String, Object> worded(Map<String, Object> cue, String title, String reason) {
        Map<String, Object> out = new java.util.LinkedHashMap<>(cue);
        out.put("display", Map.of("title", title, "reason", reason));
        return out;
    }

    @SafeVarargs
    private UUID photo(UUID placeId, double latitude, int day, byte seed, Map<String, Object>... cues) {
        UUID id = UUID.randomUUID();
        String key = storage.save(id, new byte[]{seed, 2, 3}, "image/png");
        ImageAsset asset = new ImageAsset(id, "image/png", 3, key, latitude, 20.0, LocalDateTime.of(2026, 1, day, 12, 0),
                "exif", List.of("합성"), "original", null, false);
        asset.assignOwner(owner);
        assets.save(asset);
        links.save(new PlaceAssetLink(placeId, id));
        UUID inspectionId = UUID.randomUUID();
        Inspection inspection = new Inspection(inspectionId, "f", id, null);
        inspection.update(inspectionId, "completed");
        inspections.save(inspection);
        CUES.put(inspectionId, List.of(cues));
        return id;
    }

    @Test void namesTheLevelThePhotosToProtectFirstAndWhereEachGroupIs() {
        SensitivePlace place = places.save(new SensitivePlace(UUID.randomUUID(), owner, "합성 집", "home", 10.0, 20.0, 100));
        // Two photos of one sign 11m and 22m from the place on two days, one 333m away, one 667m away
        // whose only cue has no place in the photo (an edit cannot cover it).
        UUID first = photo(place.getId(), 10.0001, 1, (byte) 1, cue("c1", "합성 간판", "high", true));
        UUID second = photo(place.getId(), 10.0002, 2, (byte) 2, cue("c1", "합성 간판", "high", true));
        UUID third = photo(place.getId(), 10.003, 3, (byte) 3, worded(cue("c1", "합성 외관", "medium", true), "합성 벽돌 아치형 정문", "특징적 외관 · 합성 근거"), cue("c2", "합성 분위기", "low", false));
        UUID fourth = photo(place.getId(), 10.006, 4, (byte) 4, cue("c1", "합성 추정", "high", false));

        Map<String, Object> run = service.run(owner, place.getId(), List.of(first, second, third, fourth));
        assertEquals("cumulative-score-v1-provisional", run.get("algorithmVersion"));
        @SuppressWarnings("unchecked") List<Map<String, Object>> groups = (List<Map<String, Object>>) run.get("groups");
        Map<String, Object> near = groups.stream().filter(group -> ((List<?>) group.get("assetIds")).contains(first)).findFirst().orElseThrow();
        Map<String, Object> middle = groups.stream().filter(group -> ((List<?>) group.get("assetIds")).contains(third)).findFirst().orElseThrow();
        assertEquals("high", near.get("riskLevel"));
        assertEquals("caution", middle.get("riskLevel"));

        // The photos to protect first: never the one an edit cannot change; their points add up to the drop.
        Map<?, ?> priority = (Map<?, ?>) run.get("protectionPriority");
        @SuppressWarnings("unchecked") List<Map<String, Object>> picks = (List<Map<String, Object>>) priority.get("photos");
        assertEquals(run.get("score"), priority.get("scoreBefore"));
        int before = (Integer) priority.get("scoreBefore"), after = (Integer) priority.get("scoreAfter");
        assertTrue(after < before);
        assertEquals(Set.of(first, second, third), Set.copyOf(picks.stream().map(pick -> pick.get("assetId")).toList()));
        assertEquals(before - after, picks.stream().mapToInt(pick -> (Integer) pick.get("scoreReduction")).sum());
        Map<String, Object> pick = picks.stream().filter(item -> third.equals(item.get("assetId"))).findFirst().orElseThrow();
        assertEquals(middle.get("groupId"), pick.get("groupId"));
        assertEquals("합성 외관", pick.get("topCueTitle"));
        // The card wording of the single-photo inspection comes along where a cue has one; the title stays.
        assertEquals(Map.of("title", "합성 벽돌 아치형 정문", "reason", "특징적 외관 · 합성 근거"), pick.get("topCueDisplay"));
        @SuppressWarnings("unchecked") List<Map<String, Object>> middleEvidence = (List<Map<String, Object>>) middle.get("evidence");
        Map<String, Object> wordedCue = middleEvidence.stream().filter(item -> "c1".equals(item.get("cueId"))).findFirst().orElseThrow();
        assertEquals("합성 외관", wordedCue.get("title"));
        assertEquals(Map.of("title", "합성 벽돌 아치형 정문", "reason", "특징적 외관 · 합성 근거"), wordedCue.get("display"));
        assertTrue(middleEvidence.stream().filter(item -> "c2".equals(item.get("cueId"))).noneMatch(item -> item.containsKey("display")));
        assertTrue(picks.stream().filter(item -> first.equals(item.get("assetId"))).noneMatch(item -> item.containsKey("topCueDisplay")));
        assertEquals(2, pick.get("cueCount"));
        assertEquals("caution", pick.get("riskLevel"));

        // Where each group is, to the signed-in owner: its centre, its photos and how far from the place.
        Map<?, ?> map = (Map<?, ?>) near.get("map");
        int distance = (Integer) map.get("distanceMeters");
        assertTrue(distance >= 10 && distance <= 23, "distance " + distance);
        assertEquals(20.0, ((Map<?, ?>) map.get("center")).get("longitude"));
        assertEquals(Set.of(first, second), Set.copyOf(((List<?>) map.get("photos")).stream().map(item -> ((Map<?, ?>) item).get("assetId")).toList()));
        assertEquals(333, (Integer) ((Map<?, ?>) middle.get("map")).get("distanceMeters"), 2);

        // Read again it is the same; what is stored holds no position.
        Map<String, Object> again = service.getRun(owner, (UUID) run.get("runId"));
        Map<?, ?> stored = (Map<?, ?>) ((List<?>) again.get("groups")).stream()
                .filter(group -> ((List<?>) ((Map<?, ?>) group).get("assetIds")).contains(third.toString())).findFirst().orElseThrow();
        assertEquals(((Map<?, ?>) middle.get("map")).get("distanceMeters"), ((Map<?, ?>) stored.get("map")).get("distanceMeters"));
        String json = runs.findById((UUID) run.get("runId")).orElseThrow().getResultJson();
        assertFalse(json.contains("\"map\"") || json.contains("10.000") || json.contains("10.003") || json.contains("latitude"));
    }

    @TestConfiguration static class Configuration {
        @Bean @Primary AnalysisClient completedAnalysis() {
            return new AnalysisClient() {
                public Map<String, Object> create(InspectionSubmission submission, UUID id) { throw new UnsupportedOperationException(); }
                public Map<String, Object> get(UUID id) { return Map.of("status", "completed", "riskFactors", CUES.getOrDefault(id, List.of())); }
                public void delete(UUID id) {}
            };
        }
    }
}
