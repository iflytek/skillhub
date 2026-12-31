package com.iflytek.skillhub.service.eval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.config.EvalProperties;
import com.iflytek.skillhub.domain.eval.EvalCaseSpec;
import com.iflytek.skillhub.domain.eval.EvalDatasetSpec;
import com.iflytek.skillhub.domain.eval.EvalRuleSpec;
import com.iflytek.skillhub.domain.eval.EvalRuleType;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Host-side controlled LLM gateway servicing isolated {@code --network none} evaluation containers
 * over their private stdio frame channel.
 *
 * <p>Guarantees that upstream API credentials remain exclusively inside host JVM memory, pins the
 * target model on the host side so untrusted container workloads cannot escalate to unapproved
 * models, bounds upstream HTTP payloads, and supports keyless deterministic recorded tool-calling
 * replay (`llm.mode = recorded`) through the real OpenCode Agent inside Docker.
 */
public class EvalAgentLlmGateway {

    private static final Logger log = LoggerFactory.getLogger(EvalAgentLlmGateway.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };
    private static final int DEFAULT_MAX_RESPONSE_BYTES = 8 * 1024 * 1024;

    public record GatewayReply(int status, Map<String, Object> body, String error) {
        public static GatewayReply ok(Map<String, Object> body) {
            return new GatewayReply(200, body, null);
        }

        public static GatewayReply error(int status, String error) {
            return new GatewayReply(status, null, error);
        }
    }

    public record ScriptedToolCall(String toolName, Map<String, Object> arguments) {
    }

    private final EvalProperties.LlmProperties llmProperties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    private final Map<String, String> recordedCaseOutputs = new ConcurrentHashMap<>();
    private final Map<String, ScriptedToolCall> recordedExtraToolCalls = new ConcurrentHashMap<>();

    public EvalAgentLlmGateway(EvalProperties.LlmProperties llmProperties, ObjectMapper objectMapper) {
        this(llmProperties, objectMapper, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.max(5, llmProperties.getTimeoutSeconds())))
                .build());
    }

    public EvalAgentLlmGateway(EvalProperties.LlmProperties llmProperties,
                               ObjectMapper objectMapper,
                               HttpClient httpClient) {
        this.llmProperties = llmProperties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    /** Registers a deterministic assistant final output for a case in {@code recorded} mode. */
    public void registerRecordedCaseOutput(String caseId, String output) {
        recordedCaseOutputs.put(caseId, output);
    }

    /**
     * Registers an additional scripted OpenCode tool call (e.g. {@code bash}) after the {@code skill}
     * tool loads {@code SKILL.md} in {@code recorded} mode, returning the tool's output as final text
     * when no explicit case output override is set.
     */
    public void registerRecordedToolCall(String caseId, String toolName, Map<String, Object> arguments) {
        recordedExtraToolCalls.put(caseId, new ScriptedToolCall(toolName, arguments));
    }

    public void clearRecordedFixtures() {
        recordedCaseOutputs.clear();
        recordedExtraToolCalls.clear();
    }

    public GatewayReply completeChat(Long taskId,
                                     String skillSlug,
                                     String caseId,
                                     EvalDatasetSpec datasetSpec,
                                     Map<String, Object> containerRequestBody) {
        String rawMode = llmProperties.getMode();
        String mode = rawMode == null ? "" : rawMode.trim().toLowerCase(Locale.ROOT);
        return switch (mode) {
            case "disabled" -> GatewayReply.error(503, "Evaluation LLM gateway is disabled on host");
            case "recorded" -> handleRecordedAgentTurn(skillSlug, caseId, datasetSpec, containerRequestBody);
            case "openai-compatible" -> forwardOpenAiCompatible(taskId, skillSlug, containerRequestBody);
            default -> GatewayReply.error(500, "Unsupported evaluation LLM mode");
        };
    }

    private GatewayReply forwardOpenAiCompatible(Long taskId,
                                                 String skillSlug,
                                                 Map<String, Object> containerRequestBody) {
        String apiKey = llmProperties.getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            return GatewayReply.error(503, "Host evaluation LLM API key is not configured");
        }
        String baseUrl = llmProperties.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            return GatewayReply.error(503, "Host evaluation LLM baseUrl is not configured");
        }

        Map<String, Object> sanitized = new LinkedHashMap<>();
        // Always enforce the host-configured model regardless of what the container sent.
        sanitized.put("model", llmProperties.getModel());
        sanitized.put("stream", false);
        if (containerRequestBody.containsKey("messages")) {
            sanitized.put("messages", containerRequestBody.get("messages"));
        }
        if (containerRequestBody.containsKey("tools")) {
            sanitized.put("tools", containerRequestBody.get("tools"));
        }
        if (containerRequestBody.containsKey("tool_choice")) {
            sanitized.put("tool_choice", containerRequestBody.get("tool_choice"));
        }
        Object temp = containerRequestBody.get("temperature");
        sanitized.put("temperature", temp instanceof Number ? temp : 0.0);

        int timeoutSeconds = Math.max(5, llmProperties.getTimeoutSeconds());
        int maxBytes = llmProperties.getMaxResponseBytes() > 0
                ? llmProperties.getMaxResponseBytes()
                : DEFAULT_MAX_RESPONSE_BYTES;

        try {
            byte[] payload = objectMapper.writeValueAsBytes(sanitized);
            HttpRequest request = HttpRequest.newBuilder(resolveChatCompletionsUri(baseUrl.trim()))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey.trim())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                    .build();

            HttpResponse<InputStream> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofInputStream());
            byte[] respBytes;
            try (InputStream stream = response.body()) {
                respBytes = stream.readNBytes(maxBytes + 1);
            }
            if (respBytes.length > maxBytes) {
                log.warn("Eval agent LLM response exceeded {} bytes for task={} skill={}",
                        maxBytes, taskId, skillSlug);
                return GatewayReply.error(502, "Upstream LLM response exceeded maximum byte budget");
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("Eval agent LLM upstream returned HTTP {} for task={} skill={}",
                        response.statusCode(), taskId, skillSlug);
                return GatewayReply.error(response.statusCode(),
                        "Upstream LLM returned HTTP " + response.statusCode());
            }
            Map<String, Object> parsed = objectMapper.readValue(respBytes, MAP_TYPE);
            return GatewayReply.ok(parsed);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return GatewayReply.error(504, "Host LLM request interrupted");
        } catch (IOException | RuntimeException exception) {
            log.warn("Eval agent LLM call failed for task={} skill={}: {}",
                    taskId, skillSlug, exception.getClass().getSimpleName());
            return GatewayReply.error(502, "Upstream LLM communication failed");
        }
    }

    @SuppressWarnings("unchecked")
    private GatewayReply handleRecordedAgentTurn(String skillSlug,
                                                 String caseId,
                                                 EvalDatasetSpec datasetSpec,
                                                 Map<String, Object> containerRequestBody) {
        String model = llmProperties.getModel();
        List<Map<String, Object>> messages = containerRequestBody.get("messages") instanceof List<?> rawMsgs
                ? (List<Map<String, Object>>) rawMsgs
                : List.of();
        List<Map<String, Object>> tools = containerRequestBody.get("tools") instanceof List<?> rawTools
                ? (List<Map<String, Object>>) rawTools
                : List.of();

        List<String> availableToolNames = new ArrayList<>();
        for (Map<String, Object> tool : tools) {
            if (tool.get("function") instanceof Map<?, ?> fn && fn.get("name") != null) {
                availableToolNames.add(String.valueOf(fn.get("name")));
            }
        }

        List<String> toolOutputs = new ArrayList<>();
        for (Map<String, Object> msg : messages) {
            if ("tool".equals(String.valueOf(msg.get("role")))) {
                toolOutputs.add(msg.get("content") == null ? "" : String.valueOf(msg.get("content")));
            }
        }

        // Step 1: Instruct real OpenCode inside Docker to invoke its native `skill` tool on SKILL.md
        if (toolOutputs.isEmpty() && availableToolNames.contains("skill")) {
            return GatewayReply.ok(buildToolCallCompletion(
                    model,
                    "call_skill_" + UUID.randomUUID().toString().substring(0, 8),
                    "skill",
                    Map.of("name", skillSlug)
            ));
        }

        // Step 2: Optional scripted tool invocation (e.g., `bash` running an isolation probe script)
        ScriptedToolCall extraCall = caseId == null ? null : recordedExtraToolCalls.get(caseId);
        if (extraCall != null && toolOutputs.size() == 1 && availableToolNames.contains(extraCall.toolName())) {
            return GatewayReply.ok(buildToolCallCompletion(
                    model,
                    "call_extra_" + UUID.randomUUID().toString().substring(0, 8),
                    extraCall.toolName(),
                    extraCall.arguments()
            ));
        }

        // Step 3: Produce deterministic final assistant output
        String answer;
        if (caseId != null && recordedCaseOutputs.containsKey(caseId)) {
            answer = recordedCaseOutputs.get(caseId);
        } else if (extraCall != null && toolOutputs.size() >= 2) {
            String latestToolOut = toolOutputs.get(toolOutputs.size() - 1).trim();
            int firstBrace = latestToolOut.indexOf('{');
            int lastBrace = latestToolOut.lastIndexOf('}');
            answer = (firstBrace >= 0 && lastBrace > firstBrace)
                    ? latestToolOut.substring(firstBrace, lastBrace + 1)
                    : latestToolOut;
        } else {
            answer = resolveDefaultRecordedAnswer(caseId, datasetSpec);
        }
        return GatewayReply.ok(buildTextCompletion(model, answer));
    }

    private String resolveDefaultRecordedAnswer(String caseId, EvalDatasetSpec datasetSpec) {
        if (datasetSpec != null && caseId != null) {
            for (EvalCaseSpec c : datasetSpec.cases()) {
                if (caseId.equals(c.caseId())) {
                    EvalRuleSpec rule = c.rule();
                    if (rule.type() == EvalRuleType.JSON_FIELD && rule.field() != null) {
                        return buildNestedJson(rule.field(), rule.expected());
                    }
                    return rule.expected() == null ? "" : rule.expected();
                }
            }
        }
        return "recorded-opencode-ok";
    }

    private String buildNestedJson(String fieldPath, String value) {
        String[] segments = fieldPath.trim().split("\\.");
        Object current = value;
        for (int index = segments.length - 1; index >= 0; index--) {
            current = Map.of(segments[index], current);
        }
        try {
            return objectMapper.writeValueAsString(current);
        } catch (IOException exception) {
            return "{}";
        }
    }

    private Map<String, Object> buildToolCallCompletion(String model,
                                                        String callId,
                                                        String toolName,
                                                        Map<String, Object> args) {
        String argsJson;
        try {
            argsJson = objectMapper.writeValueAsString(args);
        } catch (IOException exception) {
            argsJson = "{}";
        }
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        message.put("content", null);
        message.put("tool_calls", List.of(Map.of(
                "id", callId,
                "type", "function",
                "function", Map.of(
                        "name", toolName,
                        "arguments", argsJson
                )
        )));
        return Map.of(
                "id", "chatcmpl-" + UUID.randomUUID().toString().substring(0, 12),
                "object", "chat.completion",
                "model", model,
                "choices", List.of(Map.of(
                        "index", 0,
                        "message", message,
                        "finish_reason", "tool_calls"
                )),
                "usage", Map.of("prompt_tokens", 16, "completion_tokens", 8, "total_tokens", 24)
        );
    }

    private static Map<String, Object> buildTextCompletion(String model, String text) {
        return Map.of(
                "id", "chatcmpl-" + UUID.randomUUID().toString().substring(0, 12),
                "object", "chat.completion",
                "model", model,
                "choices", List.of(Map.of(
                        "index", 0,
                        "message", Map.of(
                                "role", "assistant",
                                "content", text == null ? "" : text
                        ),
                        "finish_reason", "stop"
                )),
                "usage", Map.of("prompt_tokens", 24, "completion_tokens", 12, "total_tokens", 36)
        );
    }

    private static URI resolveChatCompletionsUri(String baseUrl) {
        String trimmed = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        if (trimmed.endsWith("/chat/completions")) {
            return URI.create(trimmed);
        }
        return URI.create(trimmed + "/chat/completions");
    }
}
