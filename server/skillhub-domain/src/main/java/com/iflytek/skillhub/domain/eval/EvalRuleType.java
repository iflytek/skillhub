package com.iflytek.skillhub.domain.eval;

/**
 * Deterministic rule evaluation strategies supported by Dataset Schema v1.
 */
public enum EvalRuleType {
    EXACT,
    CONTAINS,
    REGEX,
    JSON_FIELD
}
