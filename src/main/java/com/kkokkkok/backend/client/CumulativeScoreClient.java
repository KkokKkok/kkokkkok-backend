package com.kkokkkok.backend.client;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Calls the cumulative score service (kkokkkok-multi-research-poc, {@code POST /api/cumulative}).
 * Optional: without {@code cumulative.base-url} the backend keeps its own provisional calculation.
 * The request carries the registered place's and the photos' coordinates and the service has no
 * authentication, so only a loopback address is accepted. The response holds no coordinates.
 * A photo may also carry the clues an edit of it has covered ({@code edited}).
 */
@Component
public class CumulativeScoreClient {
    private static final ParameterizedTypeReference<Map<String, Object>> BODY = new ParameterizedTypeReference<>() {};
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "localhost", "[::1]");

    private final RestClient client;

    public CumulativeScoreClient(@Value("${cumulative.base-url:}") String url,
                                 @Value("${cumulative.timeout-seconds:30}") int timeoutSeconds) {
        if (url.isBlank()) { client = null; return; }
        URI uri = URI.create(url);
        if (uri.getScheme() == null || !Set.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || !LOOPBACK.contains(uri.getHost().toLowerCase()))
            throw new IllegalArgumentException("cumulative.base-url must be a loopback http(s) address");
        if (timeoutSeconds < 1) throw new IllegalArgumentException("cumulative.timeout-seconds must be positive");
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        client = RestClient.builder().requestFactory(factory).baseUrl(url).build();
    }

    public boolean configured() { return client != null; }

    /** Photos in request order; {@code index} is the number the service's sentences call a photo by. */
    public Map<String, Object> score(double placeLatitude, double placeLongitude, List<Photo> photos) {
        if (client == null) throw new Unavailable("not configured", null);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("place", Map.of("lat", placeLatitude, "lon", placeLongitude));
        body.put("photos", photos.stream().map(photo -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", photo.id());
            item.put("index", photo.index());
            item.put("lat", photo.latitude());
            item.put("lon", photo.longitude());
            item.put("day", photo.day());
            if (!photo.edited().isEmpty()) item.put("edited", photo.edited());
            return item;
        }).toList());
        try {
            Map<String, Object> result = client.post().uri("/api/cumulative")
                    .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(BODY);
            if (result == null || !(result.get("groups") instanceof List<?>) || !(result.get("score") instanceof Number))
                throw new Unavailable("unexpected response", null);
            return result;
        } catch (RestClientException failure) {
            throw new Unavailable(failure.getClass().getSimpleName(), failure);
        }
    }

    /**
     * {@code id} is the analysis server's inspection id; {@code day} an ISO date. {@code edited} are the
     * ids of that inspection's clues ({@code riskFactors[].id}) an edit of the photo has covered: the
     * service's person-level check reads what those edits leave, and its score does not use them.
     */
    public record Photo(String id, int index, double latitude, double longitude, String day, List<String> edited) {
        public Photo { edited = edited == null ? List.of() : List.copyOf(edited); }
        public Photo(String id, int index, double latitude, double longitude, String day) { this(id, index, latitude, longitude, day, List.of()); }
    }

    /** The service did not answer usably. The message never holds request data. */
    public static class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) { super(message, cause); }
    }
}
