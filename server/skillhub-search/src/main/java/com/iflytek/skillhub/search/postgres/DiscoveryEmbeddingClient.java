package com.iflytek.skillhub.search.postgres;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "skillhub.discovery.mode", havingValue = "vector")
public class DiscoveryEmbeddingClient {
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final URI endpoint;
    private final String model;
    private final String secret;
    private final int dimensions;
    private final String queryPrefix;
    private final String passagePrefix;
    private final DiscoveryCalibration calibration;
    final boolean taskExamples;
    final String generation;

    public DiscoveryEmbeddingClient(ObjectMapper mapper,
            @Value("${skillhub.discovery.embedding.endpoint:}") String url,
            @Value("${skillhub.discovery.embedding.external:false}") boolean external,
            @Value("${skillhub.discovery.embedding.model:intfloat/multilingual-e5-base}") String model,
            @Value("${skillhub.discovery.embedding.revision:}") String revision,
            @Value("${skillhub.discovery.embedding.secret:}") String secret,
            @Value("${skillhub.discovery.embedding.dimensions:768}") int dimensions,
            @Value("${skillhub.discovery.embedding.query-prefix:query: }") String queryPrefix,
            @Value("${skillhub.discovery.embedding.passage-prefix:passage: }") String passagePrefix,
            @Value("${skillhub.discovery.embedding.calibration-file:}") String calibrationFile,
            @Value("${skillhub.discovery.embedding.task-examples:false}") boolean taskExamples) {
        this.mapper = mapper;
        URI uri = URI.create(url);
        boolean loopback = uri.getHost() != null && Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost());
        if ((!url.isEmpty() && (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null || uri.getQuery() != null
                || !(loopback && "http".equals(uri.getScheme()) || (loopback || external) && "https".equals(uri.getScheme()))))
                || dimensions < 1 || dimensions > 16000) throw new IllegalArgumentException("Invalid discovery embedding configuration");
        this.endpoint = url.isEmpty() || revision.isBlank() ? null : uri;
        this.model = model;
        this.secret = secret;
        this.dimensions = dimensions;
        this.queryPrefix = queryPrefix;
        this.passagePrefix = passagePrefix;
        this.taskExamples = taskExamples;
        String rawGeneration = String.join("|", model, revision, Integer.toString(dimensions), queryPrefix, passagePrefix,
                taskExamples ? "v1|task-examples-v1" : "v1");
        calibration = calibrationFile.isBlank() ? null : DiscoveryCalibration.load(calibrationFile, rawGeneration, dimensions, mapper);
        generation = calibration == null ? rawGeneration : rawGeneration + "|public-han-mean-v1|" + calibration.digest();
    }

    List<String> queries(String task) { return embed(DiscoveryQueryInputs.forTask(task), queryPrefix); }
    List<String> passages(List<String> texts) { return embed(texts, passagePrefix); }

    private List<String> embed(List<String> inputs, String prefix) {
        if (endpoint == null) throw new DiscoveryUnavailableException();
        try {
            var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(30)).header("Content-Type", "application/json");
            if (!secret.isEmpty()) request.header("Authorization", "Bearer " + secret);
            var response = http.send(request.POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(
                    Map.of("model", model, "input", inputs.stream().map(text -> prefix + text).toList())))).build(), HttpResponse.BodyHandlers.ofInputStream());
            try (var stream = response.body()) {
                if (response.statusCode() != 200) throw new DiscoveryUnavailableException();
                int max = 1024 + inputs.size() * (dimensions * 40 + 256);
                byte[] body = stream.readNBytes(max + 1);
                if (body.length > max) throw new DiscoveryUnavailableException();
                JsonNode parsed = mapper.readTree(body);
                if (parsed == null) throw new DiscoveryUnavailableException();
                var data = parsed.path("data");
                if (!data.isArray() || data.size() != inputs.size()) throw new DiscoveryUnavailableException();
                String[] result = new String[inputs.size()];
                for (var row : data) {
                    var position = row.path("index");
                    int index = position.asInt(-1);
                    var vector = row.path("embedding");
                    if (!position.isIntegralNumber() || !position.canConvertToInt() || index < 0 || index >= result.length || result[index] != null
                            || !vector.isArray() || vector.size() != dimensions) throw new DiscoveryUnavailableException();
                    double[] values = new double[dimensions];
                    double norm = 0;
                    for (int i = 0; i < dimensions; i++) {
                        if (!vector.get(i).isNumber()) throw new DiscoveryUnavailableException();
                        values[i] = vector.get(i).doubleValue();
                        norm += values[i] * values[i];
                    }
                    if (!Double.isFinite(norm) || norm <= 0) throw new DiscoveryUnavailableException();
                    norm = Math.sqrt(norm);
                    for (int i = 0; i < dimensions; i++) values[i] /= norm;
                    if (calibration != null) {
                        calibration.center(inputs.get(index), values);
                        double magnitude = Math.sqrt(Arrays.stream(values).map(v -> v * v).sum());
                        if (!(magnitude > 0) || !Double.isFinite(magnitude)) throw new DiscoveryUnavailableException();
                        for (int i = 0; i < dimensions; i++) values[i] /= magnitude;
                    }
                    result[index] = Arrays.toString(values);
                }
                return List.of(result);
            }
        } catch (IOException e) {
            throw new DiscoveryUnavailableException();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DiscoveryUnavailableException();
        }
    }
}
