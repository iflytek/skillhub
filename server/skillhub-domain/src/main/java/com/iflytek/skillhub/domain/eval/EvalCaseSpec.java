package com.iflytek.skillhub.domain.eval;

/**
 * One reproducible test case inside an {@link EvalDatasetSpec}.
 */
public record EvalCaseSpec(
        String caseId,
        String input,
        EvalRuleSpec rule
) {
}
