package com.iflytek.skillhub.service.eval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.eval.EvalCaseSpec;
import com.iflytek.skillhub.domain.eval.EvalDatasetSpec;
import com.iflytek.skillhub.domain.eval.EvalRuleSpec;
import com.iflytek.skillhub.domain.eval.EvalRuleType;
import com.iflytek.skillhub.domain.eval.service.EvalDatasetValidator;
import com.iflytek.skillhub.domain.eval.service.EvalModelClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Deterministic recorded-response {@link EvalModelClient} enabling keyless offline
 * execution of the {@code auto} dataset generation pipeline in automated tests and CI.
 */
public class RecordedEvalModelClient implements EvalModelClient {

    private final ObjectMapper objectMapper;
    private final Map<String, String> recordedFixtures = new ConcurrentHashMap<>();

    public RecordedEvalModelClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** Registers or overrides a recorded raw model response for a specific skill slug. */
    public void registerFixture(String skillSlug, String rawResponse) {
        recordedFixtures.put(skillSlug, rawResponse);
    }

    public void clearFixtures() {
        recordedFixtures.clear();
    }

    @Override
    public String generateDatasetJson(DatasetGenerationPrompt prompt) {
        String customFixture = recordedFixtures.get(prompt.skillSlug());
        if (customFixture != null) {
            return customFixture;
        }
        List<EvalCaseSpec> cases = new ArrayList<>(prompt.targetCaseCount());
        for (int index = 1; index <= prompt.targetCaseCount(); index++) {
            String caseId = "auto-case-" + index;
            String input = "Execute skill '" + prompt.skillSlug() + "' (v" + prompt.skillVersion()
                    + ") verification scenario #" + index;
            EvalRuleSpec rule = new EvalRuleSpec(
                    EvalRuleType.CONTAINS,
                    prompt.skillSlug(),
                    null,
                    1.0
            );
            cases.add(new EvalCaseSpec(caseId, input, rule));
        }
        EvalDatasetSpec spec = new EvalDatasetSpec(EvalDatasetValidator.SCHEMA_V1, cases);
        try {
            return objectMapper.writeValueAsString(spec);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Failed to serialize recorded dataset fixture", exception);
        }
    }
}
