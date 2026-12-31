package com.iflytek.skillhub.domain.eval;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Scoring rule specification for one evaluation test case under Dataset Schema v1.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record EvalRuleSpec(
        EvalRuleType type,
        String expected,
        String field,
        Double weight
) {
    public double effectiveWeight() {
        return weight == null ? 1.0 : weight;
    }
}
