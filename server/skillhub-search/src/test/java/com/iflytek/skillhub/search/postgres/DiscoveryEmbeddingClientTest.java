package com.iflytek.skillhub.search.postgres;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiscoveryEmbeddingClientTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicReference<String> request = new AtomicReference<>();
    private final AtomicReference<String> response = new AtomicReference<>();
    private HttpServer server;
    private DiscoveryEmbeddingClient client;

    @BeforeEach
    void startProvider() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            try (exchange) {
                request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] bytes = response.get().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        client = new DiscoveryEmbeddingClient(json, endpoint(), false, "e5", "revision", "", 2,
                "query: ", "passage: ", "", false);
    }

    @AfterEach
    void stopProvider() {
        server.stop(0);
    }

    @Test
    void alignsShuffledRowsWithPrefixedInputAndNormalizes() throws Exception {
        response.set(body(List.of(row(1, 0, 4), row(0, 3, 4))));
        assertThat(client.passages(List.of("first", "second"))).containsExactly("[0.6, 0.8]", "[0.0, 1.0]");
        assertThat(json.readTree(request.get()).get("input")).isEqualTo(json.valueToTree(List.of("passage: first", "passage: second")));
    }

    @Test
    void embedsOriginalAndExplicitOptionsTogetherAndRejectsPartialBatches() throws Exception {
        String task = "请准备文件，遮盖个人信息或者给每页叠加水印。";
        response.set(body(List.of(row(2, 1, 0), row(0, 3, 4), row(1, 0, 4))));
        assertThat(client.queries(task)).containsExactly("[0.6, 0.8]", "[0.0, 1.0]", "[1.0, 0.0]");
        assertThat(json.readTree(request.get()).get("input")).isEqualTo(json.valueToTree(
                List.of("query: " + task, "query: 遮盖个人信息", "query: 给每页叠加水印")));
        response.set(body(List.of(row(0, 3, 4))));
        assertThatThrownBy(() -> client.queries(task)).isInstanceOf(DiscoveryUnavailableException.class);
    }

    @Test
    void boundsEnglishAlternativesAndPreservesOrdinaryTasks() {
        String task = "For tomorrow, chart sales OR total invoices.";
        assertThat(DiscoveryQueryInputs.forTask(task)).containsExactly(task, "chart sales", "total invoices");
        for (String plain : List.of("format the workbook", "或许需要查看会议记录", "X or Y", "one or two or three or four")) {
            assertThat(DiscoveryQueryInputs.forTask(plain)).containsExactly(plain);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "[{\"index\":0,\"embedding\":[1]}]", "[{\"index\":0,\"embedding\":[0,0]}]",
            "[{\"index\":0,\"embedding\":[1e999,1]}]", "[{\"index\":1,\"embedding\":[3,4]}]"})
    void reportsInvalidProviderResponsesAsUnavailable(String rows) {
        response.set(body(rows));
        assertThatThrownBy(() -> client.queries("a task")).isInstanceOf(DiscoveryUnavailableException.class);
    }

    @Test
    void selectsMeanFromInputScriptAndRejectsWrongProviderRevision(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var path = dir.resolve("calibration.json");
        java.nio.file.Files.writeString(path, """
                {"method":"public-han-mean-v1","rawGeneration":"e5|revision|2|query: |passage: |v1","han":[0.6,0],"other":[0,0.8]}
                """);
        String endpoint = endpoint();
        var calibrated = new DiscoveryEmbeddingClient(json, endpoint, false, "e5", "revision", "", 2, "query: ", "passage: ", path.toString(), false);
        response.set(body(List.of(row(0, 3, 4))));
        assertThat(calibrated.queries("整理会议")).containsExactly("[0.0, 1.0]");
        assertThat(calibrated.passages(List.of("meeting notes"))).containsExactly("[1.0, 0.0]");
        assertThat(calibrated.generation).isNotEqualTo(client.generation);
        assertThatThrownBy(() -> new DiscoveryEmbeddingClient(json, endpoint, false, "e5", "other", "", 2,
                "query: ", "passage: ", path.toString(), false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DiscoveryEmbeddingClient(json, endpoint, false, "e5", "revision", "", 2,
                "query: ", "passage: ", path.toString(), true)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void preventsUnapprovedRemoteTransfer() {
        assertThatThrownBy(() -> new DiscoveryEmbeddingClient(json, "https://example.org/v1/embeddings", false,
                "e5", "revision", "", 2, "query: ", "passage: ", "", false)).isInstanceOf(IllegalArgumentException.class);
    }

    private String endpoint() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/embeddings";
    }

    private static Map<String, Object> row(int index, double... embedding) {
        List<Double> values = new ArrayList<>(embedding.length);
        for (double value : embedding) values.add(value);
        return Map.of("object", "embedding", "index", index, "embedding", values);
    }

    private static String body(List<Map<String, Object>> rows) {
        try {
            return new ObjectMapper().writeValueAsString(Map.of("object", "list", "model", "e5", "data", rows,
                    "usage", Map.of("prompt_tokens", 1, "total_tokens", 1)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String body(String rowsJson) {
        return "{\"object\":\"list\",\"model\":\"e5\",\"data\":" + rowsJson
                + ",\"usage\":{\"prompt_tokens\":1,\"total_tokens\":1}}";
    }
}
