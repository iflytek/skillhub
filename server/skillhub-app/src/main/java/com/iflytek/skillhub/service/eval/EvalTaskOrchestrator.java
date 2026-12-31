package com.iflytek.skillhub.service.eval;

import com.iflytek.skillhub.config.EvalProperties;
import com.iflytek.skillhub.domain.eval.EvalDataset;
import com.iflytek.skillhub.domain.eval.EvalReport;
import com.iflytek.skillhub.domain.eval.EvalRunner;
import com.iflytek.skillhub.domain.eval.EvalRunnerHandle;
import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.domain.eval.EvalTaskStatus;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.shared.exception.LocalizedDomainException;
import com.iflytek.skillhub.service.eval.EvalDatasetAppService.AuditContext;
import com.iflytek.skillhub.service.eval.EvalTaskAppService.CancellationSettlement;
import com.iflytek.skillhub.service.eval.EvalTaskAppService.CreatedTaskPlan;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;

/**
 * Asynchronous evaluation task coordinator: arms wall-clock timeout watchdogs at enqueue time
 * (covering both queue wait and execution), submits work to non-blocking {@link EvalRunner}s,
 * records the live execution/container ID, polls until a terminal runner status is reached,
 * settles idempotent reports, and releases runner-owned transient buffers.
 */
@Service
@ConditionalOnProperty(prefix = "skillhub.eval", name = "enabled", havingValue = "true", matchIfMissing = true)
public class EvalTaskOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(EvalTaskOrchestrator.class);
    private static final String GENERIC_DOMAIN_FAILURE_REASON =
            "Evaluation task failed due to validation or runtime configuration error.";
    private static final String GENERIC_INTERNAL_FAILURE_REASON =
            "Internal evaluation execution error.";

    private final EvalTaskAppService taskAppService;
    private final EvalDatasetAppService datasetAppService;
    private final EvalProperties evalProperties;
    private final MessageSource messageSource;
    private final Executor executor;
    private final ScheduledExecutorService timer;
    private final Map<Long, FutureTask<Void>> activeFutures = new ConcurrentHashMap<>();
    private final Map<Long, ScheduledFuture<?>> activeWatchdogs = new ConcurrentHashMap<>();

    public EvalTaskOrchestrator(EvalTaskAppService taskAppService,
                                EvalDatasetAppService datasetAppService,
                                EvalProperties evalProperties,
                                MessageSource messageSource,
                                @Qualifier("evalTaskExecutor") Executor executor,
                                @Qualifier("evalTaskTimer") ScheduledExecutorService timer) {
        this.taskAppService = taskAppService;
        this.datasetAppService = datasetAppService;
        this.evalProperties = evalProperties;
        this.messageSource = messageSource;
        this.executor = executor;
        this.timer = timer;
    }

    /**
     * Enqueues a newly committed {@link CreatedTaskPlan} and arms its timeout watchdog immediately
     * so queued tasks cannot hang indefinitely when all worker threads are saturated.
     */
    public EvalTask enqueue(CreatedTaskPlan plan) {
        Long taskId = plan.task().getId();
        int timeoutSeconds = Math.max(1, plan.task().getTimeoutSeconds());

        FutureTask<Void> future = new FutureTask<>(() -> {
            executePipeline(plan);
            return null;
        }) {
            @Override
            protected void done() {
                activeFutures.remove(taskId, this);
                cancelWatchdog(taskId);
            }
        };

        if (activeFutures.putIfAbsent(taskId, future) != null) {
            return plan.task();
        }

        ScheduledFuture<?> watchdog = timer.schedule(
                () -> onTimeoutReached(taskId, timeoutSeconds),
                timeoutSeconds,
                TimeUnit.SECONDS
        );
        activeWatchdogs.put(taskId, watchdog);

        try {
            executor.execute(future);
            return plan.task();
        } catch (RejectedExecutionException exception) {
            activeFutures.remove(taskId, future);
            cancelWatchdog(taskId);
            log.warn("Eval task executor rejected task {}: queue capacity reached", taskId);
            taskAppService.settleFailedIfActive(taskId, "Evaluation task queue is full; please retry later.");
            return taskAppService.loadTaskInternal(taskId);
        }
    }

    /**
     * Settles user cancellation under a row lock first, then signals the underlying
     * {@link EvalRunner} and interrupts any queued or in-flight worker thread.
     */
    public EvalTask cancelTask(Long taskId,
                               String userId,
                               Map<Long, NamespaceRole> userNsRoles,
                               Set<String> platformRoles,
                               AuditContext audit) {
        CancellationSettlement settlement = taskAppService.settleUserCancellation(
                taskId, userId, userNsRoles, platformRoles, audit);
        if (settlement.newlyCancelled()) {
            cancelWatchdog(taskId);
            abortInFlightExecution(settlement.task());
        }
        return settlement.task();
    }

    private void executePipeline(CreatedTaskPlan plan) {
        Long taskId = plan.task().getId();
        int timeoutSeconds = Math.max(1, plan.task().getTimeoutSeconds());
        EvalRunner runner = null;

        try {
            Optional<EvalTask> preparingOpt = taskAppService.advanceToPreparing(taskId);
            if (preparingOpt.isEmpty()) {
                return;
            }
            EvalTask preparing = preparingOpt.get();

            Long datasetId = preparing.getDatasetId();
            if (datasetId == null && plan.autoGenerateDataset()) {
                EvalDataset generated = datasetAppService.generateAutoDatasetForAuthorizedTask(
                        preparing.getSkillId(),
                        preparing.getSkillVersion(),
                        plan.autoDatasetName(),
                        plan.autoCaseCount(),
                        preparing.getCreatedBy()
                );
                datasetId = generated.getId();
            }

            Optional<EvalTask> queuedOpt = taskAppService.bindDatasetAndAdvanceToQueued(taskId, datasetId);
            if (queuedOpt.isEmpty()) {
                return;
            }
            EvalTask queued = queuedOpt.get();

            runner = taskAppService.resolveRunnerOrThrow(queued.getRuntimeType());
            EvalDataset frozenDataset = taskAppService.loadDatasetInternal(queued.getDatasetId());

            EvalRunnerHandle handle = runner.submit(queued, frozenDataset);
            Optional<EvalTask> runningOpt = taskAppService.advanceToRunning(taskId, handle.executionId());
            if (runningOpt.isEmpty()) {
                runner.cancel(taskId);
                return;
            }

            EvalTaskStatus runnerStatus = awaitTerminalRunnerStatus(runner, taskId);
            if (runnerStatus == EvalTaskStatus.CANCELLED || Thread.currentThread().isInterrupted()) {
                runner.cancel(taskId);
                taskAppService.settleCancelledIfActive(taskId, "Cancelled during execution.");
                return;
            }
            if (runnerStatus == EvalTaskStatus.TIMEOUT) {
                taskAppService.settleTimeoutIfActive(taskId,
                        "Execution exceeded " + timeoutSeconds + "s timeout.");
                return;
            }

            Optional<EvalReport> reportOpt = runner.readReport(taskId);
            if (runnerStatus == EvalTaskStatus.FAILED || reportOpt.isEmpty()) {
                taskAppService.settleFailedIfActive(taskId,
                        "Evaluation runner finished without producing a valid report.");
                return;
            }

            taskAppService.settleSucceededWithIdempotentReport(taskId, reportOpt.get());
        } catch (LocalizedDomainException exception) {
            log.warn("Eval task {} failed with domain error: {}", taskId, exception.messageCode());
            taskAppService.settleFailedIfActive(taskId, resolveSafeStatusReason(exception));
        } catch (RuntimeException exception) {
            log.error("Eval task {} failed unexpectedly: {}",
                    taskId, exception.getClass().getSimpleName(), exception);
            taskAppService.settleFailedIfActive(taskId, GENERIC_INTERNAL_FAILURE_REASON);
        } finally {
            cancelWatchdog(taskId);
            if (runner != null) {
                try {
                    runner.release(taskId);
                } catch (RuntimeException releaseException) {
                    log.debug("Runner release hook failed for task {}: {}",
                            taskId, releaseException.getMessage());
                }
            }
        }
    }

    private EvalTaskStatus awaitTerminalRunnerStatus(EvalRunner runner, Long taskId) {
        long pollMs = Math.max(10L, evalProperties.getRunnerPollIntervalMs());
        while (true) {
            EvalTaskStatus status = runner.status(taskId);
            if (status.isTerminal()) {
                return status;
            }
            if (Thread.currentThread().isInterrupted()) {
                return EvalTaskStatus.CANCELLED;
            }
            try {
                Thread.sleep(pollMs);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return EvalTaskStatus.CANCELLED;
            }
        }
    }

    private String resolveSafeStatusReason(LocalizedDomainException exception) {
        String code = exception.messageCode();
        String rendered = messageSource.getMessage(code, exception.messageArgs(), null, Locale.ENGLISH);
        if (rendered == null || rendered.isBlank() || rendered.equals(code)) {
            return GENERIC_DOMAIN_FAILURE_REASON;
        }
        return rendered;
    }

    private void onTimeoutReached(Long taskId, int timeoutSeconds) {
        activeWatchdogs.remove(taskId);
        try {
            boolean transitioned = taskAppService.settleTimeoutIfActive(
                    taskId, "Execution exceeded " + timeoutSeconds + "s timeout.");
            if (transitioned) {
                log.warn("Eval task {} timed out after {}s; aborting runner", taskId, timeoutSeconds);
                EvalTask task = taskAppService.loadTaskInternal(taskId);
                abortInFlightExecution(task);
            }
        } catch (RuntimeException exception) {
            log.error("Failed to settle timeout watchdog for eval task {}", taskId, exception);
        }
    }

    private void cancelWatchdog(Long taskId) {
        ScheduledFuture<?> watchdog = activeWatchdogs.remove(taskId);
        if (watchdog != null) {
            watchdog.cancel(false);
        }
    }

    /** Returns {@code true} if {@code taskId} is currently queued or executing in this JVM instance. */
    public boolean isTaskActiveInCurrentProcess(Long taskId) {
        return taskId != null && activeFutures.containsKey(taskId);
    }

    /**
     * Aborts any residual local watchdog, worker future, and runner state for a task that has
     * already been settled to a terminal status by lifecycle recovery.
     */
    public void forceAbortTaskExecution(Long taskId, String runtimeType) {
        if (taskId == null) {
            return;
        }
        cancelWatchdog(taskId);
        if (runtimeType != null && !runtimeType.isBlank()) {
            try {
                EvalRunner runner = taskAppService.resolveRunnerOrThrow(runtimeType);
                runner.cancel(taskId);
                runner.release(taskId);
            } catch (RuntimeException exception) {
                log.debug("Runner cleanup hook skipped during recovery for task {}: {}",
                        taskId, exception.getMessage());
            }
        }
        FutureTask<Void> future = activeFutures.remove(taskId);
        if (future != null) {
            future.cancel(true);
        }
    }

    private void abortInFlightExecution(EvalTask task) {
        try {
            EvalRunner runner = taskAppService.resolveRunnerOrThrow(task.getRuntimeType());
            runner.cancel(task.getId());
        } catch (RuntimeException exception) {
            log.debug("Runner cancel hook skipped for task {}: {}",
                    task.getId(), exception.getMessage());
        }
        FutureTask<Void> future = activeFutures.remove(task.getId());
        if (future != null) {
            future.cancel(true);
        }
    }
}
