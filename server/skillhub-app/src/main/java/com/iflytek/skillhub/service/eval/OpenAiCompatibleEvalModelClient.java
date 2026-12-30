package com.iflytek.skillhub.service.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.config.EvalProperties;
import com.iflytek.skillhub.domain.eval.service.EvalModelClient;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * OpenAI-compatible {@link EvalModelClient} supporting OpenRouter, DeepSeek, Qwen, Gemma, and
 * other chat-completions providers with bounded response-stream reading and credential redaction.
 */
public class OpenAiCompatibleEvalModelClient implements EvalModelClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleEvalModelClient.class);
    private static final int DEFAULT_MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    private static final String THINK_OPEN = "<think>";
    private static final String THINK_CLOSE = "</think>";

    private static final String SYSTEM_PROMPT = """
            You are an evaluation dataset generator for Agent Skills.
            Output ONLY a valid JSON object strictly conforming to Dataset Schema v1 with NO extra commentary:
            {
              "schemaVersion": "v1",
              "cases": [
                {
                  "caseId": "case-1",
                  "input": "Concrete user task invoking the skill",
                  "rule": {
                    "type": "CONTAINS",
                    "expected": "Expected substring, exact text, regex, or JSON field value",
                    "weight": 1.0
                  }
                }
              ]
            }
            Allowed rule.type values: EXACT, CONTAINS, REGEX, JSON_FIELD.
            When rule.type is JSON_FIELD, also include a non-empty "field" property (e.g. "status").
            Ensure every caseId is unique, every input and expected string is non-empty, and weights are positive.
            """;

    private final EvalProperties.LlmProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenAiCompatibleEvalModelClient(EvalProperties.LlmProperties properties,
                                           ObjectMapper objectMapper) {
        this(properties, objectMapper, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.max(5, properties.getTimeoutSeconds())))
                .build());
    }

    public OpenAiCompatibleEvalModelClient(EvalProperties.LlmProperties properties,
                                           ObjectMapper objectMapper,
                                           HttpClient httpClient) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    @Override
    public String generateDatasetJson(DatasetGenerationPrompt prompt) {
        String apiKey = properties.getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw new DomainBadRequestException("error.eval.llm.apiKeyMissing");
        }
        String baseUrl = properties.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new DomainBadRequestException("error.eval.llm.generationFailed");
        }

        URI endpoint = resolveChatCompletionsUri(baseUrl.trim());
        int timeoutSeconds = Math.max(5, properties.getTimeoutSeconds());
        int maxResponseBytes = properties.getMaxResponseBytes() > 0
                ? properties.getMaxResponseBytes()
                : DEFAULT_MAX_RESPONSE_BYTES;

        String userPrompt = "Generate exactly " + prompt.targetCaseCount()
                + " realistic evaluation test cases for Skill '" + prompt.skillSlug()
                + "' (version " + prompt.skillVersion() + ").\n\n"
                + "--- SKILL.md ---\n" + prompt.skillMarkdown();

        Map<String, Object> requestBody = Map.of(
                "model", properties.getModel(),
                "temperature", 0.2,
                "messages", List.of(
                        Map.of("role", "system", "content", SYSTEM_PROMPT),
                        Map.of("role", "user", "content", userPrompt)
                )
        );

        try {
            byte[] payload = objectMapper.writeValueAsBytes(requestBody);
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey.trim())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                    .build();

            HttpResponse<InputStream> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofInputStream());
            String responseBody = readBoundedResponseBody(response.body(), maxResponseBytes);

            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("Eval LLM dataset generation returned HTTP {} for skill {}@{}",
                        response.statusCode(), prompt.skillSlug(), prompt.skillVersion());
                throw new DomainBadRequestException("error.eval.llm.generationFailed");
            }

            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
            if (contentNode.isMissingNode() || contentNode.asText().isBlank()) {
                log.warn("Eval LLM response missing choices[0].message.content for skill {}@{}",
                        prompt.skillSlug(), prompt.skillVersion());
                throw new DomainBadRequestException("error.eval.llm.generationFailed");
            }
            return stripLeadingThinkingBlocks(contentNode.asText());
        } catch (DomainBadRequestException exception) {
            throw exception;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            log.warn("Eval LLM dataset generation interrupted for skill {}@{}",
                    prompt.skillSlug(), prompt.skillVersion());
            throw new DomainBadRequestException("error.eval.llm.generationFailed");
        } catch (IOException | RuntimeException exception) {
            log.warn("Eval LLM dataset generation failed for skill {}@{}: {}",
                    prompt.skillSlug(), prompt.skillVersion(), exception.getClass().getSimpleName());
            throw new DomainBadRequestException("error.eval.llm.generationFailed");
        }
    }

    private static String readBoundedResponseBody(InputStream stream, int maxBytes) throws IOException {
        try (InputStream bodyStream = stream) {
            byte[] bytes = bodyStream.readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) {
                throw new DomainBadRequestException("error.eval.llm.responseTooLarge", maxBytes);
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    static String stripLeadingThinkingBlocks(String content) {
        if (content == null) {
            return "";
        }
        String lower = content.toLowerCase(Locale.ROOT);
        int cursor = 0;
        int len = content.length();
        while (cursor < len) {
            while (cursor < len && Character.isWhitespace(content.charAt(cursor))) {
                cursor++;
            }
            if (!lower.startsWith(THINK_OPEN, cursor)) {
                break;
            }
            int closeIdx = lower.indexOf(THINK_CLOSE, cursor + THINK_OPEN.length());
            if (closeIdx < 0) {
                break;
            }
            cursor = closeIdx + THINK_CLOSE.length();
        }
        String stripped = content.substring(cursor).trim();
        return stripped.isEmpty() ? content.trim() : stripped;
    }

    private static URI resolveChatCompletionsUri(String baseUrl) {
        String trimmed = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        if (trimmed.endsWith("/chat/completions")) {
            return URI.create(trimmed);
        }
        return URI.create(trimmed + "/chat/completions");
    }
}
