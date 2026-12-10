package com.iflytek.skillhub.search.postgres;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
        server.createContext("/vectors", exchange -> {
            try (exchange) {
                request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] bytes = response.get().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        client = new DiscoveryEmbeddingClient(json, "http://127.0.0.1:" + server.getAddress().getPort() + "/vectors",
                false, "e5", "revision", "", 2, "query: ", "passage: ", "", false);
    }

    @AfterEach
    void stopProvider() {
        server.stop(0);
    }

    @Test
    void alignsShuffledRowsWithPrefixedInputAndNormalizes() throws Exception {
        response.set("""
                {"data":[{"index":1,"embedding":[0,4]},{"index":0,"embedding":[3,4]}]}
                """);
        assertThat(client.passages(List.of("first", "second"))).containsExactly("[0.6, 0.8]", "[0.0, 1.0]");
        assertThat(json.readTree(request.get()).get("input")).isEqualTo(json.valueToTree(List.of("passage: first", "passage: second")));
    }

    @Test
    void embedsOriginalAndExplicitOptionsTogetherAndRejectsPartialBatches() throws Exception {
        String task = "请准备文件，遮盖个人信息或者给每页叠加水印。";
        response.set("""
                {"data":[{"index":2,"embedding":[1,0]},{"index":0,"embedding":[3,4]},{"index":1,"embedding":[0,4]}]}
                """);
        assertThat(client.queries(task)).containsExactly("[0.6, 0.8]", "[0.0, 1.0]", "[1.0, 0.0]");
        assertThat(json.readTree(request.get()).get("input")).isEqualTo(json.valueToTree(
                List.of("query: " + task, "query: 遮盖个人信息", "query: 给每页叠加水印")));
        response.set("{\"data\":[{\"index\":0,\"embedding\":[3,4]}]}");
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
        response.set("{\"data\":" + rows + "}");
        assertThatThrownBy(() -> client.queries("a task")).isInstanceOf(DiscoveryUnavailableException.class);
    }

    @Test
    void selectsMeanFromInputScriptAndRejectsWrongProviderRevision(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var path = dir.resolve("calibration.json");
        java.nio.file.Files.writeString(path, """
                {"method":"public-han-mean-v1","rawGeneration":"e5|revision|2|query: |passage: |v1","han":[0.6,0],"other":[0,0.8]}
                """);
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/vectors";
        var calibrated = new DiscoveryEmbeddingClient(json, endpoint, false, "e5", "revision", "", 2, "query: ", "passage: ", path.toString(), false);
        response.set("{\"data\":[{\"index\":0,\"embedding\":[3,4]}]}");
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
        assertThatThrownBy(() -> new DiscoveryEmbeddingClient(json, "https://example.org/vectors", false,
                "e5", "revision", "", 2, "query: ", "passage: ", "", false)).isInstanceOf(IllegalArgumentException.class);
    }
}
