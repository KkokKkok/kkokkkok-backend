package com.kkokkkok.backend;

import com.sun.net.httpserver.HttpServer;
import com.kkokkkok.backend.client.NodeAnalysisClient;
import com.kkokkkok.backend.config.AnalysisClientConfig;
import com.kkokkkok.backend.converter.InspectionConverter;
import com.kkokkkok.backend.validation.InspectionValidator;
import com.kkokkkok.backend.web.dto.InspectionRequest;
import com.kkokkkok.backend.apiPayload.exception.ApiFailure;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NodeAnalysisClientTest {
    @Test void sendsMultipartAndRetrievesJobWithoutLeakingUpstreamError() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var id = UUID.randomUUID(); var key = UUID.randomUUID();
        var request = new AtomicReference<String>();
        server.createContext("/api/inspections", exchange -> {
            if (!"secret".equals(exchange.getRequestHeaders().getFirst("X-Analysis-Api-Key"))) { exchange.sendResponseHeaders(401,-1); exchange.close(); return; }
            request.set(exchange.getRequestMethod() + " " + exchange.getRequestHeaders().getFirst("Idempotency-Key") + " "
                    + exchange.getRequestHeaders().getFirst("X-Analysis-Consent") + " "
                    + new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            var json = exchange.getRequestMethod().equals("GET")
                    ? "{\"inspectionId\":\""+id+"\",\"status\":\"completed\",\"riskSummary\":{\"score\":null,\"level\":\"pending\"},\"riskFactors\":[{\"id\":\"cue-1\",\"bbox\":[0.1,0.2,0.5,0.6],\"coordinateSpace\":\"analysis-normalized\"}]}"
                    : "{\"inspectionId\":\""+id+"\",\"status\":\"queued\"}";
            var body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type","application/json");
            exchange.sendResponseHeaders(200,body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        server.start();
        try {
            var client = new NodeAnalysisClient(new AnalysisClientConfig().analysisRestClient("http://127.0.0.1:"+server.getAddress().getPort(),"secret",2),"configured",true);
            var assetId=UUID.randomUUID();
            var input = new com.kkokkkok.backend.domain.InspectionSubmission(assetId,
                    new byte[]{(byte)255,(byte)216,(byte)255,0},"image/jpeg",null,null,null,"서울 합성 위치","synthetic-fingerprint");
            assertEquals(id.toString(),client.create(input,key).get("inspectionId"));
            assertTrue(request.get().contains(key.toString()));
            assertTrue(request.get().contains("true"));
            assertFalse(request.get().contains("name=\"address\""));
            assertFalse(request.get().contains("서울 합성 위치"));
            assertTrue(request.get().contains("compareHistory")); assertFalse(request.get().contains("private.jpg"));
            // No capture position: neither coordinate part is sent.
            assertFalse(request.get().contains("name=\"latitude\"")); assertFalse(request.get().contains("name=\"longitude\""));
            var gpsInput = new com.kkokkkok.backend.domain.InspectionSubmission(assetId,
                    new byte[]{(byte)255,(byte)216,(byte)255,0},"image/jpeg",37.5,126.9,null,null,"synthetic-gps-fingerprint");
            client.create(gpsInput,UUID.randomUUID());
            assertFalse(request.get().contains("name=\"address\""));
            // The capture position goes to the analysis server as two plain decimals.
            assertEquals("37.5",partValue(request.get(),"latitude")); assertEquals("126.9",partValue(request.get(),"longitude"));
            // A very small value is still written without an exponent.
            client.create(new com.kkokkkok.backend.domain.InspectionSubmission(assetId,
                    new byte[]{(byte)255,(byte)216,(byte)255,0},"image/jpeg",0.00001,-0.00002,null,null,"synthetic-small-fingerprint"),UUID.randomUUID());
            for (String name : new String[]{"latitude","longitude"}) assertTrue(partValue(request.get(),name).matches("-?\\d{1,3}(\\.\\d+)?"),partValue(request.get(),name));
            assertEquals(0.00001,Double.parseDouble(partValue(request.get(),"latitude"))); assertEquals(-0.00002,Double.parseDouble(partValue(request.get(),"longitude")));
            // One coordinate alone, or one outside the globe, sends neither.
            for (Double[] bad : new Double[][]{{37.5,null},{null,126.9},{91.0,126.9},{37.5,181.0},{Double.NaN,126.9}}) {
                client.create(new com.kkokkkok.backend.domain.InspectionSubmission(assetId,
                        new byte[]{(byte)255,(byte)216,(byte)255,0},"image/jpeg",bad[0],bad[1],null,null,"synthetic-bad-fingerprint"),UUID.randomUUID());
                assertFalse(request.get().contains("name=\"latitude\"")); assertFalse(request.get().contains("name=\"longitude\""));
            }
            var converted = new InspectionConverter().fromNode(client.get(id),id);
            assertEquals("completed",converted.status());
            var riskSummary = (java.util.Map<?,?>)converted.details().get("riskSummary");
            assertNull(riskSummary.get("score"));
            var riskFactors = (java.util.List<?>)converted.details().get("riskFactors");
            assertEquals(java.util.List.of(0.1,0.2,0.5,0.6),((java.util.Map<?,?>)riskFactors.get(0)).get("bbox"));
            assertEquals(502,assertThrows(ApiFailure.class,()->new InspectionConverter().fromNode(client.get(id),UUID.randomUUID())).status);
            var unauthenticated = new NodeAnalysisClient(new AnalysisClientConfig().analysisRestClient("http://127.0.0.1:"+server.getAddress().getPort(),"wrong",2),"configured",true);
            assertEquals(502,assertThrows(ApiFailure.class,()->unauthenticated.get(id)).status);
        } finally {server.stop(0);}
    }

    /** The text of one multipart form field, or null when the request has no such part. */
    private static String partValue(String request,String name) {
        var match=java.util.regex.Pattern.compile("name=\""+name+"\"[^\\r\\n]*\\r\\n(?:[^\\r\\n]+\\r\\n)*\\r\\n([^\\r\\n]*)\\r\\n").matcher(request);
        return match.find()?match.group(1):null;
    }

    @Test void rejectsInvalidPhotoAndReportsMissingConfiguration() {
        var client = new NodeAnalysisClient(new AnalysisClientConfig().analysisRestClient("","",2),"",false);
        assertEquals(503,assertThrows(ApiFailure.class,()->client.get(UUID.randomUUID())).status);
        UUID assetId=UUID.randomUUID();
        var asset=new com.kkokkkok.backend.service.ImageAssetService.StoredAsset(assetId,"image/jpeg","not an image".getBytes(),null,null,null);
        assertEquals(415,assertThrows(ApiFailure.class,()->new InspectionValidator().validate(new InspectionRequest(assetId),asset)).status);
    }

    @Test void refusesExternalImageAnalysisUnlessExplicitlyEnabled() {
        var client = new NodeAnalysisClient(new AnalysisClientConfig().analysisRestClient("http://127.0.0.1:3000","key",2),"configured",false);
        var submission = new com.kkokkkok.backend.domain.InspectionSubmission(UUID.randomUUID(),
                new byte[]{(byte)255,(byte)216,(byte)255,0},"image/jpeg",null,null,null,"합성 위치","fingerprint");
        assertEquals(503,assertThrows(ApiFailure.class,()->client.create(submission,UUID.randomUUID())).status);
    }
}
