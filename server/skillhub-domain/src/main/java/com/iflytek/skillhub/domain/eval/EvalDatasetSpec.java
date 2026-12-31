package com.iflytek.skillhub.domain.eval;

import java.util.List;

/**
 * Canonical Dataset Schema v1 payload shared by both {@code custom} ({@code USER_PROVIDED})
 * and {@code auto} ({@code MODEL_GENERATED}) evaluation datasets.
 */
public record EvalDatasetSpec(
        String schemaVersion,
        List<EvalCaseSpec> cases
) {
}
