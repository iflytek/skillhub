package com.iflytek.skillhub.service.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.config.EvalConfig;
import com.iflytek.skillhub.config.EvalProperties;
import com.iflytek.skillhub.domain.eval.EvalDatasetSpec;
import com.iflytek.skillhub.domain.eval.service.EvalDatasetValidator;
import com.iflytek.skillhub.domain.eval.service.EvalModelClient;
import com.iflytek.skillhub.domain.eval.service.EvalModelClient.DatasetGenerationPrompt;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenAiCompatibleEvalModelClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final EvalDatasetValidator validator = new EvalDatasetValidator(objectMapper);

    @Test
    void sendsChatCompletionsRequestBoundsResponseStreamAndRedactsSecretsOnFailure() throws IOException {
        AtomicReference<String> authHeader = new AtomicReference<>();
        AtomicReference<String> requestJson = new AtomicReference<>();
        AtomicReference<Integer> statusToReturn = new AtomicReference<>(200);
        AtomicReference<String> customResponseBody = new AtomicReference<>(null);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestJson.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            int code = statusToReturn.get();
            String override = customResponseBody.get();
            String body = override != null ? override : (code == 200
                    ? """
                    {
                      "choices": [
                        {
                          "message": {
                            "content": "{\\"schemaVersion\\":\\"v1\\",\\"cases\\":[{\\"caseId\\":\\"c1\\",\\"input\\":\\"run\\",\\"rule\\":{\\"type\\":\\"CONTAINS\\",\\"expected\\":\\"done\\"}}]}"
                          }
                        }
                      ]
                    }
                    """
                    : "{\"error\":\"rate limited for fake-secret-token-123\"}");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            EvalProperties.LlmProperties props = new EvalProperties.LlmProperties();
            props.setBaseUrl("http://127.0.0.1:" + port + "/v1");
            props.setApiKey("fake-secret-token-123");
            props.setModel("deepseek/deepseek-v4.1-flash-1214");
            props.setTimeoutSeconds(10);
            props.setMaxResponseBytes(2048);

            OpenAiCompatibleEvalModelClient client = new OpenAiCompatibleEvalModelClient(props, objectMapper);
            DatasetGenerationPrompt prompt = new DatasetGenerationPrompt(
                    "log-parser", "1.0.0", "# Log Parser\nExtracts error lines.", 1);

            String raw = client.generateDatasetJson(prompt);
            assertThat(authHeader.get()).isEqualTo("Bearer fake-secret-token-123");
            JsonNode sent = objectMapper.readTree(requestJson.get());
            assertThat(sent.path("model").asText()).isEqualTo("deepseek/deepseek-v4.1-flash-1214");

            EvalDatasetSpec validated = validator.parseAndValidate(raw);
            assertThat(validated.cases()).hasSize(1);
            assertThat(validated.cases().get(0).caseId()).isEqualTo("c1");

            // Oversized upstream stream is truncated safely
            customResponseBody.set("X".repeat(4096));
            assertThatThrownBy(() -> client.generateDatasetJson(prompt))
                    .isInstanceOf(DomainBadRequestException.class)
                    .extracting(ex -> ((DomainBadRequestException) ex).messageCode())
                    .isEqualTo("error.eval.llm.responseTooLarge");

            customResponseBody.set(null);
            statusToReturn.set(429);
            assertThatThrownBy(() -> client.generateDatasetJson(prompt))
                    .isInstanceOf(DomainBadRequestException.class)
                    .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("fake-secret-token-123"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void defaultModeIsDisabledAndUnknownModeFailsFast() {
        EvalConfig config = new EvalConfig();
        EvalProperties defaultProps = new EvalProperties();
        assertThat(defaultProps.getLlm().getMode()).isEqualTo("disabled");

        EvalModelClient disabledClient = config.evalModelClient(defaultProps, objectMapper);
        DatasetGenerationPrompt prompt = new DatasetGenerationPrompt("demo", "1.0.0", "# Demo", 2);
        assertThatThrownBy(() -> disabledClient.generateDatasetJson(prompt))
                .isInstanceOf(DomainBadRequestException.class)
                .extracting(ex -> ((DomainBadRequestException) ex).messageCode())
                .isEqualTo("error.eval.llm.notConfigured");

        EvalProperties bogusProps = new EvalProperties();
        bogusProps.getLlm().setMode("typo-mode");
        assertThatThrownBy(() -> config.evalModelClient(bogusProps, objectMapper))
                .isInstanceOf(IllegalStateException.class);

        assertThat(defaultProps.getLlm().getTimeoutSeconds()).isEqualTo(180);
        String withThink = "<think>\nReasoning about edge cases...\n</think>\n```json\n"
                + "{\"schemaVersion\":\"v1\",\"cases\":[{\"caseId\":\"c1\",\"input\":\"hi\","
                + "\"rule\":{\"type\":\"CONTAINS\",\"expected\":\"hello\"}}]}\n```";
        String cleaned = OpenAiCompatibleEvalModelClient.stripLeadingThinkingBlocks(withThink);
        assertThat(validator.parseAndValidate(cleaned).cases()).hasSize(1);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SKILLHUB_EVAL_LIVE_OPENROUTER_TEST", matches = "true")
    void liveOpenRouterGeneratesValidSchemaV1Dataset() {
        String apiKey = System.getenv("SKILLHUB_EVAL_LLM_API_KEY");
        assertThat(apiKey).isNotBlank();

        EvalProperties.LlmProperties props = new EvalProperties.LlmProperties();
        props.setBaseUrl(System.getenv().getOrDefault("SKILLHUB_EVAL_LLM_BASE_URL", "https://openrouter.ai/api/v1"));
        props.setApiKey(apiKey);
        props.setModel(System.getenv().getOrDefault("SKILLHUB_EVAL_LLM_MODEL", "deepseek/deepseek-v4.1-flash-1214"));
        props.setTimeoutSeconds(60);

        OpenAiCompatibleEvalModelClient client = new OpenAiCompatibleEvalModelClient(props, objectMapper);
        String skillMd = """
                ---
                name: word-counter
                description: Counts words and lines in a text snippet and prints a summary.
                ---
                # Word Counter Skill
                When asked to analyze text, count the words and output `words=<N>`.
                """;
        String raw = client.generateDatasetJson(
                new DatasetGenerationPrompt("word-counter", "1.0.0", skillMd, 3));
        EvalDatasetSpec spec = validator.parseAndValidate(raw);
        assertThat(spec.schemaVersion()).isEqualTo("v1");
        assertThat(spec.cases()).hasSize(3);
    }
}
