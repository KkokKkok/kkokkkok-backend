package com.kkokkkok.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kkokkkok.backend.client.CumulativeScoreClient;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** Contract with a local stub server (synthetic values); not the real cumulative score service. */
class CumulativeScoreClientTest {
    @Test void postsPlaceAndPhotosAndReadsTheAnswer() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var request = new AtomicReference<String>();
        var status = new AtomicInteger(200);
        var answer = new AtomicReference<>("{\"algorithmVersion\":\"exposure-score-v4\",\"score\":88,\"groups\":[]}");
        server.createContext("/api/cumulative", exchange -> {
            request.set(exchange.getRequestMethod() + " " + exchange.getRequestHeaders().getFirst("Content-Type") + " "
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            var body = answer.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.get(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            var client = new CumulativeScoreClient("http://127.0.0.1:" + server.getAddress().getPort(), 2);
            assertTrue(client.configured());
            var photos = List.of(new CumulativeScoreClient.Photo("11111111-1111-4111-8111-111111111111", 1, 10.5, 20.5, "2026-01-02"));
            assertEquals(88, client.score(10.0, 20.0, photos).get("score"));
            assertTrue(request.get().startsWith("POST application/json"));
            assertTrue(request.get().contains("\"place\":{"));
            assertTrue(request.get().contains("\"id\":\"11111111-1111-4111-8111-111111111111\""));
            assertTrue(request.get().contains("\"index\":1"));
            assertTrue(request.get().contains("\"lat\":10.5"));
            assertTrue(request.get().contains("\"lon\":20.5"));
            assertTrue(request.get().contains("\"day\":\"2026-01-02\""));
            // A photo no edit has covered anything of goes out as before; one with covered clues names them.
            assertFalse(request.get().contains("\"edited\""));
            client.score(10.0, 20.0, List.of(photos.get(0),
                    new CumulativeScoreClient.Photo("22222222-2222-4222-8222-222222222222", 2, 10.5, 20.5, "2026-01-03", List.of("clue-3", "clue-5"))));
            assertTrue(request.get().contains("\"id\":\"22222222-2222-4222-8222-222222222222\",\"index\":2,\"lat\":10.5,\"lon\":20.5,\"day\":\"2026-01-03\",\"edited\":[\"clue-3\",\"clue-5\"]"));
            assertEquals(1, request.get().split("\"edited\"", -1).length - 1);

            // An answer without a score, and an upstream error, are both "unavailable"; the message holds no request data.
            answer.set("{\"groups\":[]}");
            var shape = assertThrows(CumulativeScoreClient.Unavailable.class, () -> client.score(10.0, 20.0, photos));
            assertFalse(shape.getMessage().contains("10.5"));
            answer.set("{\"error\":\"x\"}");
            status.set(500);
            assertThrows(CumulativeScoreClient.Unavailable.class, () -> client.score(10.0, 20.0, photos));
        } finally { server.stop(0); }
    }

    @Test void isOffWithoutAnAddressAndAcceptsLoopbackOnly() {
        assertFalse(new CumulativeScoreClient("", 30).configured());
        assertThrows(IllegalArgumentException.class, () -> new CumulativeScoreClient("http://example.invalid:3020", 30));
        assertThrows(IllegalArgumentException.class, () -> new CumulativeScoreClient("ftp://127.0.0.1:3020", 30));
        assertThrows(IllegalArgumentException.class, () -> new CumulativeScoreClient("http://user@127.0.0.1:3020", 30));
        assertTrue(new CumulativeScoreClient("http://localhost:3020", 30).configured());
    }
}
