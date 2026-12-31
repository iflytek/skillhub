package com.iflytek.skillhub.domain.eval;

import java.time.Instant;
import java.util.Objects;

/**
 * Handle returned by an {@link EvalRunner} when a task is accepted for execution.
 */
public record EvalRunnerHandle(
        Long taskId,
        String executionId,
        String runtimeType,
        Instant submittedAt
) {
    public EvalRunnerHandle {
        Objects.requireNonNull(taskId, "taskId must not be null");
        if (executionId == null || executionId.isBlank()) {
            throw new IllegalArgumentException("executionId must not be blank");
        }
        if (runtimeType == null || runtimeType.isBlank()) {
            throw new IllegalArgumentException("runtimeType must not be blank");
        }
        Objects.requireNonNull(submittedAt, "submittedAt must not be null");
        executionId = executionId.trim();
        runtimeType = runtimeType.trim();
    }
}
