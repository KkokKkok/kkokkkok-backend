package com.kkokkkok.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kkokkkok.backend.domain.ImageAsset;
import com.kkokkkok.backend.repository.ImageAssetRepository;
import com.kkokkkok.backend.repository.InspectionRepository;
import com.kkokkkok.backend.repository.SensitivePlaceRepository;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The prepared-data loader with a synthetic seed folder (two made-up photos and a made-up place). */
@SpringBootTest
class LocalSeedServiceTest {
    private static final Path SEED = Path.of("build/seed-test/seed").toAbsolutePath();
    private static final UUID RUN_1 = UUID.fromString("cccccccc-0000-4000-8000-000000000001");
    private static final UUID RUN_2 = UUID.fromString("cccccccc-0000-4000-8000-000000000002");
    private static final UUID RUN_3 = UUID.fromString("cccccccc-0000-4000-8000-000000000003");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        Files.createDirectories(SEED.resolve("photos"));
        Files.write(SEED.resolve("photos/01.jpg"), new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, 1});
        Files.write(SEED.resolve("photos/02.jpg"), new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, 2});
        Files.writeString(SEED.resolve("manifest.json"), """
                {"version":1,
                 "place":{"name":"합성 장소","category":"other","latitude":10.0,"longitude":20.0,"radiusMeters":500},
                 "photos":[
                  {"file":"photos/01.jpg","contentType":"image/jpeg","latitude":10.0001,"longitude":20.0001,"capturedAt":"2026-01-02T03:04:05","labels":["합성"],"inspectionId":"%s"},
                  {"file":"photos/02.jpg","contentType":"image/jpeg","latitude":null,"longitude":null,"capturedAt":null,"labels":[],"inspectionId":"%s"}]}
                """.formatted(RUN_1, RUN_2), StandardCharsets.UTF_8);
        // A second bundle in a folder of its own: a place with its photo linked.
        Files.createDirectories(SEED.resolve("extra/photos"));
        Files.write(SEED.resolve("extra/photos/03.jpg"), new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, 3});
        Files.writeString(SEED.resolve("extra/manifest.json"), """
                {"version":1,
                 "places":[{"name":"합성 장소 2","category":"home","latitude":11.0,"longitude":21.0,"radiusMeters":500,"inspectionIds":["%s"]}],
                 "photos":[{"file":"photos/03.jpg","contentType":"image/jpeg","latitude":11.0001,"longitude":21.0001,"capturedAt":"2026-01-03T12:00:00","labels":["합성 3"],"inspectionId":"%s"}]}
                """.formatted(RUN_3, RUN_3), StandardCharsets.UTF_8);
        registry.add("seed.dir", SEED::toString);
        registry.add("app.auth.enabled", () -> "true");
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:seed-test;DB_CLOSE_DELAY=-1");
        registry.add("assets.storage-root", () -> "build/seed-test/assets");
    }

    @Autowired LocalSeedService seed;
    @Autowired ImageAssetRepository assets;
    @Autowired InspectionRepository inspections;
    @Autowired SensitivePlaceRepository places;
    @Autowired com.kkokkkok.backend.repository.PlaceAssetLinkRepository links;
    @Autowired AssetStorage storage;

    @Test void loadsThePreparedPhotosOnceForTheFirstAccount() {
        assertEquals(0, assets.count());   // no account at start: nothing loaded

        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        seed.seedFor(first);
        seed.seedFor(first);
        seed.seedFor(second);

        List<ImageAsset> own = assets.findAllByOwnerInstallationIdOrderByCreatedAtDesc(first);
        assertEquals(3, own.size());
        assertEquals(3, assets.count());
        assertEquals(3, inspections.count());
        ImageAsset located = assets.findById(inspections.findByInspectionId(RUN_1).orElseThrow().getAssetId()).orElseThrow();
        assertEquals("available", located.getLocationStatus());
        assertEquals(LocalDateTime.parse("2026-01-02T03:04:05"), located.getCapturedAt());
        assertEquals("original", located.getAssetRole());
        assertEquals(4, storage.read(located.getStorageKey()).length);
        assertEquals("completed", inspections.findByInspectionId(RUN_2).orElseThrow().getStatus());
        ImageAsset unlocated = assets.findById(inspections.findByInspectionId(RUN_2).orElseThrow().getAssetId()).orElseThrow();
        assertEquals("unavailable", unlocated.getLocationStatus());

        // The places go to the account that owns the prepared photos, once; a place's photos are linked to it.
        var ownPlaces = places.findAllByInstallationIdOrderByCreatedAtAsc(first);
        assertEquals(List.of("합성 장소", "합성 장소 2"), ownPlaces.stream().map(place -> place.getName()).toList());
        assertTrue(links.findAllByPlaceIdOrderByCreatedAtDesc(ownPlaces.get(0).getId()).isEmpty());
        var linked = links.findAllByPlaceIdOrderByCreatedAtDesc(ownPlaces.get(1).getId());
        assertEquals(1, linked.size());
        assertEquals(inspections.findByInspectionId(RUN_3).orElseThrow().getAssetId(), linked.get(0).getAssetId());
        assertTrue(places.findAllByInstallationIdOrderByCreatedAtAsc(second).isEmpty());
    }
}
