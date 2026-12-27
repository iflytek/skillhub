package com.iflytek.skillhub.domain.eval.service;

import java.util.Objects;

/**
 * Port for generating Dataset Schema v1 test suites from a Skill's {@code SKILL.md} specification.
 * Concrete adapters provide real LLM invocation or deterministic recorded-response replay.
 */
public interface EvalModelClient {

    String generateDatasetJson(DatasetGenerationPrompt prompt);

    record DatasetGenerationPrompt(
            String skillSlug,
            String skillVersion,
            String skillMarkdown,
            int targetCaseCount
    ) {
        public DatasetGenerationPrompt {
            Objects.requireNonNull(skillSlug, "skillSlug must not be null");
            Objects.requireNonNull(skillVersion, "skillVersion must not be null");
            Objects.requireNonNull(skillMarkdown, "skillMarkdown must not be null");
            if (targetCaseCount <= 0 || targetCaseCount > EvalDatasetValidator.MAX_CASES) {
                throw new IllegalArgumentException("targetCaseCount out of bounds: " + targetCaseCount);
            }
        }
    }
}
