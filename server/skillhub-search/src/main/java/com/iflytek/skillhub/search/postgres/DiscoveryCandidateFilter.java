package com.iflytek.skillhub.search.postgres;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "skillhub.discovery.filter.enabled", havingValue = "true")
final class DiscoveryCandidateFilter {
    static final int WINDOW = 20;
    private final ObjectMapper mapper;
    private final URI endpoint;
    private final double threshold;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    DiscoveryCandidateFilter(ObjectMapper mapper, @Value("${skillhub.discovery.filter.endpoint}") URI endpoint,
                             @Value("${skillhub.discovery.filter.threshold}") double threshold) {
        if (!"http".equals(endpoint.getScheme()) || endpoint.getHost() == null
                || !Set.of("127.0.0.1", "[::1]").contains(endpoint.getHost()) || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null || endpoint.getFragment() != null || !Double.isFinite(threshold)) {
            throw new IllegalArgumentException("Expected loopback discovery filter and finite raw-score threshold");
        }
        this.mapper = mapper;
        this.endpoint = endpoint;
        this.threshold = threshold;
    }

    BitSet accepted(String task, List<String> descriptions) {
        var accepted = new BitSet(descriptions.size());
        if (descriptions.isEmpty()) return accepted;
        try {
            var payload = mapper.writeValueAsBytes(Map.of("query", task, "texts", descriptions, "raw_scores", true));
            var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(payload)).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200 || response.body().length > 16384) throw new DiscoveryUnavailableException();
            var scores = mapper.readTree(response.body());
            if (scores == null || !scores.isArray() || scores.size() != descriptions.size()) throw new DiscoveryUnavailableException();
            var seen = new BitSet(descriptions.size());
            for (var score : scores) {
                var index = score.path("index");
                var value = score.path("score");
                if (!index.isIntegralNumber() || !index.canConvertToInt() || index.intValue() < 0
                        || index.intValue() >= descriptions.size() || seen.get(index.intValue())
                        || !value.isNumber() || !Double.isFinite(value.doubleValue())) throw new DiscoveryUnavailableException();
                seen.set(index.intValue());
                if (value.doubleValue() >= threshold) accepted.set(index.intValue());
            }
            return accepted;
        } catch (IOException e) {
            throw new DiscoveryUnavailableException();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DiscoveryUnavailableException();
        }
    }
}
