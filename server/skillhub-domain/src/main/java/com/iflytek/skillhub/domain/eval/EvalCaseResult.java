package com.iflytek.skillhub.domain.eval;

/**
 * Per-case evaluation outcome produced by the rule-based evaluator.
 */
public record EvalCaseResult(
        String caseId,
        String input,
        String expected,
        String actual,
        boolean passed,
        double score,
        String reason
) {
    public EvalCaseResult {
        if (caseId == null || caseId.isBlank()) {
            throw new IllegalArgumentException("caseId must not be blank");
        }
        if (Double.isNaN(score) || Double.isInfinite(score) || score < 0.0 || score > 1.0) {
            throw new IllegalArgumentException("score must be within [0.0, 1.0]");
        }
        caseId = caseId.trim();
        input = input == null ? "" : input;
        expected = expected == null ? "" : expected;
        actual = actual == null ? "" : actual;
        reason = reason == null ? "" : reason;
    }
}
