package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.domain.eval.EvalDataset;
import java.time.Instant;

/**
 * Transport representation of an evaluation dataset exposing both the persisted
 * {@code source} enum ({@code USER_PROVIDED} / {@code MODEL_GENERATED}) and UI
 * {@code displayType} ({@code custom} / {@code auto}) without leaking internal
 * object-storage keys.
 */
public record EvalDatasetResponse(
        Long id,
        Long namespaceId,
        Long skillId,
        String name,
        String source,
        String displayType,
        String schemaVersion,
        String status,
        boolean frozen,
        int caseCount,
        String createdBy,
        Instant createdAt,
        Instant frozenAt
) {
    public static EvalDatasetResponse from(EvalDataset dataset) {
        return new EvalDatasetResponse(
                dataset.getId(),
                dataset.getNamespaceId(),
                dataset.getSkillId(),
                dataset.getName(),
                dataset.getSource().name(),
                dataset.displayType(),
                dataset.getSchemaVersion(),
                dataset.getStatus().name(),
                dataset.isFrozen(),
                dataset.getCaseCount(),
                dataset.getCreatedBy(),
                dataset.getCreatedAt(),
                dataset.getFrozenAt()
        );
    }
}
