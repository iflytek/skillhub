package com.iflytek.skillhub.search.postgres;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "skillhub.discovery.mode", havingValue = "vector")
public class DiscoveryEmbeddingClient {
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final String ENDPOINT_SUFFIX = "/embeddings";
    private final String model;
    private final int dimensions;
    private final String queryPrefix;
    private final String passagePrefix;
    private final DiscoveryCalibration calibration;
    private final OpenAiEmbeddingOptions options;
    private final OpenAiEmbeddingModel embeddingModel;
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
        URI uri = URI.create(url);
        boolean loopback = uri.getHost() != null && Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost());
        if ((!url.isEmpty() && (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null || uri.getQuery() != null
                || !(loopback && "http".equals(uri.getScheme()) || (loopback || external) && "https".equals(uri.getScheme()))
                || uri.getPath() == null || !uri.getPath().endsWith(ENDPOINT_SUFFIX)))
                || dimensions < 1 || dimensions > 16000) throw new IllegalArgumentException("Invalid discovery embedding configuration");
        this.model = model;
        this.dimensions = dimensions;
        this.queryPrefix = queryPrefix;
        this.passagePrefix = passagePrefix;
        this.taskExamples = taskExamples;
        String rawGeneration = String.join("|", model, revision, Integer.toString(dimensions), queryPrefix, passagePrefix,
                taskExamples ? "v1|task-examples-v1" : "v1");
        calibration = calibrationFile.isBlank() ? null : DiscoveryCalibration.load(calibrationFile, rawGeneration, dimensions, mapper);
        generation = calibration == null ? rawGeneration : rawGeneration + "|public-han-mean-v1|" + calibration.digest();
        this.options = OpenAiEmbeddingOptions.builder().model(model).build();
        this.embeddingModel = url.isEmpty() || revision.isBlank() ? null : OpenAiEmbeddingModel.builder()
                .openAiClient(DiscoveryOpenAi.client(baseUrl(uri), secret, TIMEOUT))
                .options(options)
                .build();
    }

    List<String> queries(String task) { return embed(DiscoveryQueryInputs.forTask(task), queryPrefix); }
    List<String> passages(List<String> texts) { return embed(texts, passagePrefix); }

    private List<String> embed(List<String> inputs, String prefix) {
        if (embeddingModel == null) throw new DiscoveryUnavailableException();
        try {
            var request = new EmbeddingRequest(inputs.stream().map(text -> prefix + text).toList(), options);
            EmbeddingResponse response = embeddingModel.call(request);
            var rows = response == null ? null : response.getResults();
            if (rows == null || rows.size() != inputs.size()) throw new DiscoveryUnavailableException();
            String[] result = new String[inputs.size()];
            for (Embedding row : rows) {
                Integer position = row == null ? null : row.getIndex();
                float[] vector = row == null ? null : row.getOutput();
                if (position == null || position < 0 || position >= result.length || result[position] != null
                        || vector == null || vector.length != dimensions) throw new DiscoveryUnavailableException();
                double[] values = new double[dimensions];
                double norm = 0;
                for (int i = 0; i < dimensions; i++) {
                    values[i] = vector[i];
                    norm += values[i] * values[i];
                }
                if (!Double.isFinite(norm) || norm <= 0) throw new DiscoveryUnavailableException();
                norm = Math.sqrt(norm);
                for (int i = 0; i < dimensions; i++) values[i] /= norm;
                if (calibration != null) {
                    calibration.center(inputs.get(position), values);
                    double magnitude = Math.sqrt(Arrays.stream(values).map(v -> v * v).sum());
                    if (!(magnitude > 0) || !Double.isFinite(magnitude)) throw new DiscoveryUnavailableException();
                    for (int i = 0; i < dimensions; i++) values[i] /= magnitude;
                }
                result[position] = Arrays.toString(values);
            }
            return List.of(result);
        } catch (DiscoveryUnavailableException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new DiscoveryUnavailableException();
        }
    }

    private static String baseUrl(URI endpoint) {
        String value = endpoint.toString();
        return value.substring(0, value.length() - ENDPOINT_SUFFIX.length());
    }
}
