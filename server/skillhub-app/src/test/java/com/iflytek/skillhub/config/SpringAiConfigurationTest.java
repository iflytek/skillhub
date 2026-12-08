package com.iflytek.skillhub.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.service.AiCandidateSelector;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SpringAiConfigurationTest {
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, String> candidates = Map.of("pdf", "Extract text from PDF files", "csv", "Sort spreadsheet rows");
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicReference<String> request = new AtomicReference<>();
    private HttpServer endpoint;

    @AfterEach
    void closeEndpoint() {
        release.countDown();
        if (endpoint != null) endpoint.stop(0);
    }

    @Test
    void disabledByDefault() {
        new ApplicationContextRunner().withUserConfiguration(SpringAiConfiguration.class)
                .run(context -> assertThat(context).doesNotHaveBean(ChatModel.class));
    }

    @Test
    void sendsStructuredRequestAndReturnsSuppliedIds() throws Exception {
        var selector = selector("{\"ids\":[\"pdf\"]}", Duration.ofSeconds(4));
        assertThat(selector.select("Extract a document", candidates)).containsExactly("pdf");
        var sent = json.readTree(request.get());
        assertThat(sent.at("/response_format/type").asText()).isEqualTo("json_schema");
        assertThat(sent.at("/model").asText()).isEqualTo("fixture-model");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"ids\":[\"missing\"]}", "{\"ids\":[\"pdf\",\"pdf\"]}", "broken-json"})
    void rejectsUntrustedSelections(String reply) throws Exception {
        var selector = selector(reply, Duration.ofSeconds(4));
        assertThatThrownBy(() -> selector.select("Extract a document", candidates)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void stalledEndpointTimesOut() throws Exception {
        var selector = selector(null, Duration.ofMillis(350));
        assertThatThrownBy(() -> selector.select("Extract a document", candidates)).isInstanceOf(RuntimeException.class);
        assertThat(request.get()).isNotNull();
    }

    @Test
    @EnabledIfSystemProperty(named = "skillhub.ai.live", matches = "true")
    void configuredModelSelectsFromSyntheticCandidates() {
        var model = new SpringAiConfiguration().skillHubChatModel(System.getProperty("skillhub.ai.base-url"),
                System.getenv().getOrDefault("SKILLHUB_AI_API_KEY", ""), System.getProperty("skillhub.ai.model"), Duration.ofSeconds(90));
        assertThat(new AiCandidateSelector(model, json).select("Extract text from a scanned PDF", candidates)).containsExactly("pdf");
    }

    private AiCandidateSelector selector(String reply, Duration timeout) throws Exception {
        endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                request.set(new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                if (reply == null) {
                    try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    return;
                }
                byte[] body = json.writeValueAsBytes(Map.of("id", "fixture", "model", "fixture-model", "created", 1,
                        "object", "chat.completion", "choices", List.of(Map.of("index", 0, "finish_reason", "stop",
                                "message", Map.of("role", "assistant", "content", reply)))));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        endpoint.start();
        return new AiCandidateSelector(new SpringAiConfiguration().skillHubChatModel(
                "http://127.0.0.1:" + endpoint.getAddress().getPort() + "/v1", "", "fixture-model", timeout), json);
    }
}
