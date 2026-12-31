package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.domain.eval.EvalDatasetSpec;

/**
 * Frozen dataset metadata paired with its immutable Dataset Schema v1 snapshot payload.
 */
public record EvalDatasetSnapshotResponse(
        EvalDatasetResponse dataset,
        EvalDatasetSpec snapshot
) {
}
