package com.kkokkkok.backend;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** Deleting one history record at a time, with the stub analysis driver. */
@SpringBootTest
@AutoConfigureMockMvc
class RecordDeletionApiTest {
    private static final Path STORAGE = Path.of("build/record-deletion-assets").toAbsolutePath();
    private static final String KEY = "deletion-test-key";
    private static final UUID INSTALLATION_ID = UUID.fromString("22222222-2222-4222-8222-222222222222");

    @Autowired MockMvc mvc;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.api-key", () -> KEY);
        registry.add("analysis.provider", () -> "stub");
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:record-deletion;DB_CLOSE_DELAY=-1");
        registry.add("assets.storage-root", () -> STORAGE.toString());
    }

    @BeforeEach
    void cleanStorage() throws Exception {
        if (Files.exists(STORAGE)) {
            try (var paths = Files.walk(STORAGE)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception e) { throw new RuntimeException(e); }
                });
            }
        }
    }

    @Test
    void deletingTheLastInspectionAlsoDeletesThePhotoAndItsPlaceLink() throws Exception {
        String assetId = upload();
        String placeId = createPlace();
        mvc.perform(post("/api/places/{id}/assets", placeId).header("X-App-Api-Key", KEY)
                        .header("X-Installation-Id", INSTALLATION_ID).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assetId\":\"" + assetId + "\"}"))
                .andExpect(status().isOk());
        String first = inspect(assetId);
        String second = inspect(assetId);

        mvc.perform(delete("/api/inspections/{id}", first).header("X-App-Api-Key", KEY))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/inspections").param("assetId", assetId).header("X-App-Api-Key", KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].inspectionId").value(second));
        mvc.perform(get("/api/inspections/{id}", first).header("X-App-Api-Key", KEY))
                .andExpect(status().isNotFound());

        mvc.perform(delete("/api/inspections/{id}", second).header("X-App-Api-Key", KEY))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/assets/{id}", assetId).header("X-App-Api-Key", KEY))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/places/{id}/assets", placeId).header("X-App-Api-Key", KEY)
                        .header("X-Installation-Id", INSTALLATION_ID))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(delete("/api/inspections/{id}", second).header("X-App-Api-Key", KEY))
                .andExpect(status().isNotFound());
    }

    @Test
    void deletingAPhotoAlsoDeletesItsInspections() throws Exception {
        String assetId = upload();
        String inspectionId = inspect(assetId);

        mvc.perform(delete("/api/assets/{id}", assetId).header("X-App-Api-Key", KEY))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/inspections/{id}", inspectionId).header("X-App-Api-Key", KEY))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/inspections/{id}", inspectionId).header("X-App-Api-Key", KEY))
                .andExpect(status().isNotFound());
    }

    @Test
    void deletingACumulativeRunKeepsThePlaceAndOnlyTheOwnerCanDeleteIt() throws Exception {
        String assetId = upload();
        String placeId = createPlace();
        mvc.perform(post("/api/places/{id}/assets", placeId).header("X-App-Api-Key", KEY)
                        .header("X-Installation-Id", INSTALLATION_ID).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assetId\":\"" + assetId + "\"}"))
                .andExpect(status().isOk());
        String body = mvc.perform(post("/api/cumulative-runs").header("X-App-Api-Key", KEY)
                        .header("X-Installation-Id", INSTALLATION_ID).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"placeId\":\"" + placeId + "\",\"assetIds\":[\"" + assetId + "\"]}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String runId = JsonPath.read(body, "$.runId");

        mvc.perform(delete("/api/cumulative-runs/{id}", runId).header("X-App-Api-Key", KEY)
                        .header("X-Installation-Id", UUID.randomUUID()))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/cumulative-runs/{id}", runId).header("X-App-Api-Key", KEY)
                        .header("X-Installation-Id", INSTALLATION_ID))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/cumulative-runs/{id}", runId).header("X-App-Api-Key", KEY)
                        .header("X-Installation-Id", INSTALLATION_ID))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/places/{id}/assets", placeId).header("X-App-Api-Key", KEY)
                        .header("X-Installation-Id", INSTALLATION_ID))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
    }

    private String upload() throws Exception {
        var photo = new MockMultipartFile("photo", "synthetic.jpg", "image/jpeg",
                new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0});
        String body = mvc.perform(multipart("/api/assets").file(photo).header("X-App-Api-Key", KEY))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.assetId");
    }

    private String createPlace() throws Exception {
        String body = mvc.perform(post("/api/places").header("X-App-Api-Key", KEY)
                        .header("X-Installation-Id", INSTALLATION_ID).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"테스트 장소\",\"category\":\"home\",\"latitude\":37.5,\"longitude\":127.0}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.placeId");
    }

    /** Starts a stub inspection; the stored status stays "queued", so deletion has to ask the analysis driver. */
    private String inspect(String assetId) throws Exception {
        String body = mvc.perform(post("/api/inspections").header("X-App-Api-Key", KEY)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"assetId\":\"" + assetId + "\"}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.inspectionId");
    }
}
