package com.iflytek.skillhub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Selects from the supplied candidates. Callers own authorization and retrieval. */
@Service
@ConditionalOnProperty(name = "skillhub.ai.enabled", havingValue = "true")
public class AiCandidateSelector {
    private static final String SCHEMA = """
            {"type":"object","properties":{"ids":{"type":"array","items":{"type":"string"}}},
             "required":["ids"],"additionalProperties":false}
            """;
    private final ChatModel model;
    private final ObjectMapper json;

    public AiCandidateSelector(ChatModel model, ObjectMapper json) {
        this.model = model;
        this.json = json;
    }

    public List<String> select(String task, Map<String, String> candidates) {
        if (candidates.isEmpty()) {
            return List.of();
        }
        try {
            String input = json.writeValueAsString(Map.of("task", task, "candidates", candidates));
            var prompt = new Prompt(List.of(new SystemMessage("Select candidate IDs that fit the task. Return an empty ids array if none fit."),
                    new UserMessage(input)), OpenAiChatOptions.builder().model(model.getDefaultOptions().getModel())
                            .outputSchema(SCHEMA).build());
            var response = model.call(prompt);
            if (response == null || response.getResult() == null || response.getResult().getOutput().getText() == null) {
                throw new IllegalStateException("Model returned no selection");
            }
            JsonNode root = json.readTree(response.getResult().getOutput().getText());
            JsonNode ids = root.path("ids");
            if (root.size() != 1 || !ids.isArray()) {
                throw new IllegalStateException("Invalid model selection");
            }
            var selected = new ArrayList<String>(ids.size());
            var seen = new HashSet<String>();
            for (JsonNode id : ids) {
                if (!id.isTextual() || !candidates.containsKey(id.textValue()) || !seen.add(id.textValue())) {
                    throw new IllegalStateException("Invalid model selection");
                }
                selected.add(id.textValue());
            }
            return List.copyOf(selected);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid selection JSON");
        }
    }
}
