package com.iflytek.skillhub.domain.eval;

import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EvalTaskStateMachineTest {

    private static final Instant T0 = Instant.parse("2026-12-27T09:00:00Z");
    private static final Instant T1 = Instant.parse("2026-12-27T09:00:05Z");
    private static final Instant T2 = Instant.parse("2026-12-27T09:00:10Z");
    private static final Instant T3 = Instant.parse("2026-12-27T09:00:20Z");
    private static final Instant T4 = Instant.parse("2026-12-27T09:00:30Z");
    private static final Instant T5 = Instant.parse("2026-12-27T09:00:40Z");

    @Test
    void happyPathTransitionsReachSucceededWithReportAndTimestamps() {
        EvalTask task = EvalTask.create(1L, 10L, 20L, "1.0.0", 100L, "python-agent", 300, "user-1", T0);

        assertThat(task.getStatus()).isEqualTo(EvalTaskStatus.PENDING);
        assertThat(task.getSkillVersionId()).isEqualTo(20L);
        assertThat(task.isActive()).isTrue();
        assertThat(task.isTerminal()).isFalse();

        task.markPreparing(T1);
        assertThat(task.getStatus()).isEqualTo(EvalTaskStatus.PREPARING);

        task.markQueued(T2);
        assertThat(task.getStatus()).isEqualTo(EvalTaskStatus.QUEUED);

        task.markRunning("container-abc", T3);
        assertThat(task.getStatus()).isEqualTo(EvalTaskStatus.RUNNING);
        assertThat(task.getContainerId()).isEqualTo("container-abc");
        assertThat(task.getStartedAt()).isEqualTo(T3);

        task.markScoring(T4);
        assertThat(task.getStatus()).isEqualTo(EvalTaskStatus.SCORING);

        task.markSucceeded(999L, T5);
        assertThat(task.getStatus()).isEqualTo(EvalTaskStatus.SUCCEEDED);
        assertThat(task.getReportId()).isEqualTo(999L);
        assertThat(task.getFinishedAt()).isEqualTo(T5);
        assertThat(task.getUpdatedAt()).isEqualTo(T5);
        assertThat(task.isTerminal()).isTrue();
        assertThat(task.isActive()).isFalse();
    }

    @Test
    void autoTaskCanBindDatasetDuringPreparingAndRejectsBindingAfterQueued() {
        EvalTask task = EvalTask.create(1L, 10L, 20L, "1.0.0", null, "python-agent", 300, "user-1", T0);
        task.markPreparing(T1);

        assertThatThrownBy(() -> task.markQueued(T2))
                .isInstanceOf(DomainConflictException.class);

        task.bindDataset(100L, T2);
        task.bindDataset(100L, T2);
        assertThatThrownBy(() -> task.bindDataset(101L, T2))
                .isInstanceOf(DomainConflictException.class);

        task.markQueued(T3);
        assertThat(task.getStatus()).isEqualTo(EvalTaskStatus.QUEUED);
        assertThat(task.getDatasetId()).isEqualTo(100L);

        assertThatThrownBy(() -> task.bindDataset(100L, T4))
                .isInstanceOf(DomainConflictException.class)
                .extracting(ex -> ((DomainConflictException) ex).messageCode())
                .isEqualTo("error.eval.task.datasetBindNotAllowed");
    }

    @Test
    void preparingTimeoutAndTerminalLockingAreEnforced() {
        EvalTask prepTimeoutTask = EvalTask.create(1L, 10L, 20L, "1.0.0", null, "python-agent", 60, "user-1", T0);
        prepTimeoutTask.markPreparing(T1);
        prepTimeoutTask.markTimeout("auto dataset model generation timed out", T2);
        assertThat(prepTimeoutTask.getStatus()).isEqualTo(EvalTaskStatus.TIMEOUT);

        EvalTask task = EvalTask.create(1L, 10L, 20L, "1.0.0", 100L, "python-agent", 300, "user-1", T0);
        assertThatThrownBy(() -> task.markRunning("c1", T1))
                .isInstanceOf(DomainConflictException.class);

        task.markPreparing(T1);
        task.markQueued(T2);
        task.markRunning("c1", T3);
        task.markTimeout("execution exceeded 300s", T4);

        assertThat(task.getStatus()).isEqualTo(EvalTaskStatus.TIMEOUT);
        assertThat(task.getStatusReason()).isEqualTo("execution exceeded 300s");
        assertThat(task.getFinishedAt()).isEqualTo(T4);

        assertThatThrownBy(() -> task.markFailed("late failure", T5))
                .isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(() -> task.markCancelled("late cancel", T5))
                .isInstanceOf(DomainConflictException.class);
        assertThat(task.getStatus()).isEqualTo(EvalTaskStatus.TIMEOUT);
    }

    @Test
    void cancelRequestIsIdempotentAndCannotCancelDuringScoring() {
        EvalTask task = EvalTask.create(1L, 10L, 20L, "1.0.0", 100L, "python-agent", 300, "user-1", T0);
        task.requestCancel(T1);
        task.requestCancel(T2);
        assertThat(task.isCancelRequested()).isTrue();

        task.markCancelled(null, T3);
        assertThat(task.getStatus()).isEqualTo(EvalTaskStatus.CANCELLED);
        assertThat(task.getStatusReason()).isEqualTo("cancelled by user");
        assertThat(task.getFinishedAt()).isEqualTo(T3);

        EvalTask scoringTask = EvalTask.create(1L, 10L, 20L, "1.0.0", 100L, "python-agent", 300, "user-1", T0);
        scoringTask.markPreparing(T1);
        scoringTask.markQueued(T2);
        scoringTask.markRunning("c2", T3);
        scoringTask.markScoring(T4);

        assertThatThrownBy(() -> scoringTask.markCancelled("too late", T5))
                .isInstanceOf(DomainConflictException.class);
    }

    @Test
    void reportAttachmentAndMarkSucceededNeverMutateReportIdBeforeScoring() {
        EvalTask task = EvalTask.create(1L, 10L, 20L, "1.0.0", 100L, "python-agent", 300, "user-1", T0);

        // Premature markSucceeded or attachReportId must fail cleanly without dirtying reportId
        assertThatThrownBy(() -> task.markSucceeded(500L, T1))
                .isInstanceOf(DomainConflictException.class);
        assertThat(task.getReportId()).isNull();

        assertThatThrownBy(() -> task.attachReportId(500L))
                .isInstanceOf(DomainConflictException.class)
                .extracting(ex -> ((DomainConflictException) ex).messageCode())
                .isEqualTo("error.eval.task.reportAttachNotAllowed");
        assertThat(task.getReportId()).isNull();

        task.markPreparing(T1);
        task.markQueued(T2);
        task.markRunning("c1", T3);
        task.markScoring(T4);

        task.attachReportId(500L);
        task.attachReportId(500L);
        assertThat(task.getReportId()).isEqualTo(500L);

        assertThatThrownBy(() -> task.attachReportId(501L))
                .isInstanceOf(DomainConflictException.class);
        assertThat(task.getReportId()).isEqualTo(500L);

        assertThatThrownBy(() -> task.markSucceeded(501L, T5))
                .isInstanceOf(DomainConflictException.class);
        assertThat(task.getStatus()).isEqualTo(EvalTaskStatus.SCORING);
        assertThat(task.getReportId()).isEqualTo(500L);

        task.markSucceeded(500L, T5);
        assertThat(task.getStatus()).isEqualTo(EvalTaskStatus.SUCCEEDED);
    }

    @Test
    void invalidConstructorArgumentsAreRejected() {
        assertThatThrownBy(() -> EvalTask.create(1L, 10L, 20L, " ", 100L, "python-agent", 300, "user-1", T0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> EvalTask.create(1L, 10L, 20L, "1.0.0", 100L, "python-agent", 0, "user-1", T0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> EvalTask.create(1L, 10L, 20L, "1.0.0", 100L, "python-agent", 300, " ", T0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
