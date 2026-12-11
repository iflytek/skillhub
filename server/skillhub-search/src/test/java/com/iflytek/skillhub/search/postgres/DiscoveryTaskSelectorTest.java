package com.iflytek.skillhub.search.postgres;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiscoveryTaskSelectorTest {
    private static final List<DiscoveryTaskSelector.Candidate> CANDIDATES = List.of(
            new DiscoveryTaskSelector.Candidate("Deduplication", "Merge duplicate customer records."),
            new DiscoveryTaskSelector.Candidate("Data quality", "Report missing values for each column."));

    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicReference<String> output = new AtomicReference<>();
    private final AtomicReference<String> responseEnvelope = new AtomicReference<>();
    private final AtomicReference<String> input = new AtomicReference<>();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger redirectedCalls = new AtomicInteger();
    private HttpServer server;
    private DiscoveryTaskSelector selector;

    @BeforeEach
    void startProvider() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                input.set(mapper.readTree(exchange.getRequestBody()).toString());
                if (responseEnvelope.get() == null && output.get() == null) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                byte[] response = responseEnvelope.get() == null
                        ? mapper.writeValueAsBytes(Map.of("choices", List.of(Map.of("finish_reason", "stop",
                                "message", Map.of("content", output.get())))))
                        : responseEnvelope.get().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.createContext("/v1/chat/completions/redirect", exchange -> {
            try (exchange) {
                redirectedCalls.incrementAndGet();
                exchange.sendResponseHeaders(503, -1);
            }
        });
        server.start();
        selector = new DiscoveryTaskSelector(mapper, "http://127.0.0.1:" + server.getAddress().getPort()
                + "/v1/chat/completions", "test-model", false);
    }

    @AfterEach
    void stopProvider() {
        server.stop(0);
    }

    @Test
    void acceptsBothCompleteAlternativesInModelOrder() throws Exception {
        output.set("""
                {"selections":[{"id":2,"evidence":"missing values for each column"},
                                {"id":1,"evidence":"Merge duplicate customer records"}]}
                """);
        String task = "给我一份有空值的字段列表，或者合并重复客户";
        assertThat(selector.select(task, CANDIDATES)).containsExactly(
                new DiscoveryTaskSelector.Selection(1, "missing values for each column"),
                new DiscoveryTaskSelector.Selection(0, "Merge duplicate customer records"));
        var wire = mapper.readTree(input.get());
        assertThat(mapper.readTree(wire.path("messages").path(1).path("content").asText()).path("task").textValue()).isEqualTo(task);
        assertThat(wire.path("model").asText()).isEqualTo("test-model");
        assertThat(wire.path("max_tokens").asInt()).isEqualTo(4096);
        var format = wire.path("response_format");
        assertThat(format.path("type").asText()).isEqualTo("json_schema");
        assertThat(format.path("json_schema").path("strict").asBoolean()).isTrue();
        assertThat(format.path("json_schema").path("schema").at("/properties/selections/items/properties/id/type").asText())
                .isEqualTo("integer");
    }

    @Test
    void acceptsEmptySelectionButPropagatesProviderFailure() {
        output.set("{\"selections\":[]}");
        assertThat(selector.select("Verify whether the contract is enforceable", CANDIDATES)).isEmpty();
        output.set(null);
        assertThatThrownBy(() -> selector.select("Verify whether the contract is enforceable", CANDIDATES))
                .isInstanceOf(DiscoveryUnavailableException.class);
        assertThat(calls.get()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "null", "{\"selections\":[]} {}",
            "{\"selections\":[{\"id\":0,\"evidence\":\"Merge\"}]}",
            "{\"selections\":[{\"id\":1.0,\"evidence\":\"Merge\"}]}",
            "{\"selections\":[{\"id\":1,\"evidence\":\"Merge\"},{\"id\":1,\"evidence\":\"Merge\"}]}",
            "{\"selections\":[{\"id\":2,\"evidence\":\"Merge duplicate customer records\"}]}",
            "{\"selections\":[{\"id\":1,\"evidence\":\" \"}]}"})
    void rejectsInvalidOutputWithoutPresentingItAsNoMatch(String response) {
        output.set(response);
        assertThatThrownBy(() -> selector.select("Clean this spreadsheet", CANDIDATES))
                .isInstanceOf(DiscoveryUnavailableException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"{\\\"selections\\\":[]}\"}}]}",
            "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"{\\\"selections\\\":[]}\"}},{}]}"})
    void rejectsInvalidCompletionEnvelope(String response) {
        responseEnvelope.set(response);
        assertThatThrownBy(() -> selector.select("Clean this spreadsheet", CANDIDATES))
                .isInstanceOf(DiscoveryUnavailableException.class);
    }

    @Test
    void doesNotFollowProviderRedirects() {
        server.removeContext("/v1/chat/completions");
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Location", "/v1/chat/completions/redirect");
                exchange.sendResponseHeaders(307, -1);
            }
        });
        assertThatThrownBy(() -> selector.select("Clean this spreadsheet", CANDIDATES))
                .isInstanceOf(DiscoveryUnavailableException.class);
        assertThat(redirectedCalls.get()).isZero();
    }
}
