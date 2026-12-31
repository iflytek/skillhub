package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.domain.eval.EvalTask;
import java.time.Instant;

/**
 * Transport representation of an {@link EvalTask} without leaking internal container or storage paths.
 */
public record EvalTaskResponse(
        Long id,
        Long namespaceId,
        Long skillId,
        Long skillVersionId,
        String skillVersion,
        Long datasetId,
        String runtimeType,
        String status,
        String statusReason,
        int timeoutSeconds,
        boolean cancelRequested,
        Long reportId,
        String createdBy,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt,
        Instant updatedAt
) {
    public static EvalTaskResponse from(EvalTask task) {
        return new EvalTaskResponse(
                task.getId(),
                task.getNamespaceId(),
                task.getSkillId(),
                task.getSkillVersionId(),
                task.getSkillVersion(),
                task.getDatasetId(),
                task.getRuntimeType(),
                task.getStatus().name(),
                task.getStatusReason(),
                task.getTimeoutSeconds(),
                task.isCancelRequested(),
                task.getReportId(),
                task.getCreatedBy(),
                task.getCreatedAt(),
                task.getStartedAt(),
                task.getFinishedAt(),
                task.getUpdatedAt()
        );
    }
}
