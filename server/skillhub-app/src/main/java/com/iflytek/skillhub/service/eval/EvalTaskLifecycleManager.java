package com.iflytek.skillhub.service.eval;

import com.iflytek.skillhub.config.EvalProperties;
import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.service.eval.EvalTaskAppService.TaskRecoveryResult;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Post-restart state reconciliation and periodic abnormal-resource janitor for the Skill
 * evaluation platform.
 *
 * <p>Design invariants:
 * <ul>
 *   <li>PostgreSQL ({@code eval_task.status}, {@code eval_task.container_id}, and
 *       {@code eval_report}) is treated as the single source of truth; in-memory runner state is
 *       consulted only to protect actively executing tasks in the current JVM.</li>
 *   <li>If an {@code eval_report} row was already persisted before an abrupt shutdown, recovery
 *       completes the task to {@code SUCCEEDED} with the existing report ID, preventing duplicate
 *       report generation.</li>
 *   <li>All external Docker CLI calls and filesystem deletions execute strictly outside database
 *       transactions after the row-locked state settlement commits.</li>
 * </ul>
 */
@Service
@ConditionalOnProperty(prefix = "skillhub.eval", name = "enabled", havingValue = "true", matchIfMissing = true)
public class EvalTaskLifecycleManager {

    private static final Logger log = LoggerFactory.getLogger(EvalTaskLifecycleManager.class);
    private static final String STARTUP_RECOVERY_REASON =
            "Evaluation task interrupted by service restart before completion.";
    private static final String DEADLINE_SWEEP_REASON =
            "Evaluation task exceeded maximum execution and recovery deadline.";

    public record ReconciliationSummary(int tasksRecoveredToSucceeded,
                                        int tasksSettledAbnormal,
                                        int orphanContainersRemoved,
                                        int orphanStageDirsRemoved) {
        public static final ReconciliationSummary EMPTY = new ReconciliationSummary(0, 0, 0, 0);

        public int totalSettledTasks() {
            return tasksRecoveredToSucceeded + tasksSettledAbnormal;
        }
    }

    private final EvalTaskAppService taskAppService;
    private final EvalTaskOrchestrator orchestrator;
    private final SkillStageExtractor stageExtractor;
    private final EvalProperties evalProperties;
    private final Clock clock;
    private final ReentrantLock sweepLock = new ReentrantLock();

    public EvalTaskLifecycleManager(EvalTaskAppService taskAppService,
                                    EvalTaskOrchestrator orchestrator,
                                    SkillStageExtractor stageExtractor,
                                    EvalProperties evalProperties,
                                    Clock clock) {
        this.taskAppService = taskAppService;
        this.orchestrator = orchestrator;
        this.stageExtractor = stageExtractor;
        this.evalProperties = evalProperties;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        if (!evalProperties.getRecovery().isStartupEnabled()) {
            return;
        }
        try {
            reconcileOnStartup();
        } catch (RuntimeException exception) {
            log.error("Eval startup reconciliation encountered an unexpected error", exception);
        }
    }

    @Scheduled(fixedDelayString = "${skillhub.eval.recovery.sweep-interval-ms:60000}")
    public void scheduledSweep() {
        if (!evalProperties.getRecovery().isScheduledEnabled()) {
            return;
        }
        if (!sweepLock.tryLock()) {
            return;
        }
        try {
            executeDeadlineAndOrphanSweep();
        } catch (RuntimeException exception) {
            log.error("Eval scheduled lifecycle sweep encountered an unexpected error", exception);
        } finally {
            sweepLock.unlock();
        }
    }

    /**
     * Reconciles non-terminal tasks left behind by a previous process crash or restart, and cleans
     * up any dangling managed Docker containers and aged staging directories.
     */
    public ReconciliationSummary reconcileOnStartup() {
        sweepLock.lock();
        try {
            EvalProperties.RecoveryProperties recoveryProps = evalProperties.getRecovery();
            boolean deadlineOnly = !recoveryProps.isStartupReconcileAllUnowned();
            int graceSeconds = Math.max(0, recoveryProps.getGraceSeconds());
            int batchSize = Math.max(1, recoveryProps.getBatchSize());
            Instant now = Instant.now(clock);

            int recoveredSucceeded = 0;
            int settledAbnormal = 0;
            long cursorId = 0L;

            while (true) {
                List<EvalTask> batch = taskAppService.findActiveTasksBatchAfterId(cursorId, batchSize);
                if (batch.isEmpty()) {
                    break;
                }
                cursorId = batch.get(batch.size() - 1).getId();

                for (EvalTask candidate : batch) {
                    Long taskId = candidate.getId();
                    if (orchestrator.isTaskActiveInCurrentProcess(taskId)) {
                        continue;
                    }
                    if (deadlineOnly && !isPastDeadline(candidate, now, graceSeconds)) {
                        continue;
                    }

                    try {
                        TaskRecoveryResult outcome = taskAppService.reconcileTaskUnderLock(
                                taskId,
                                deadlineOnly,
                                graceSeconds,
                                deadlineOnly ? DEADLINE_SWEEP_REASON : STARTUP_RECOVERY_REASON
                        );
                        if (!outcome.transitioned()) {
                            continue;
                        }
                        if (outcome.recoveredToSucceeded()) {
                            recoveredSucceeded++;
                        } else {
                            settledAbnormal++;
                        }
                        cleanupExternalResourcesForSettledTask(outcome);
                    } catch (RuntimeException taskException) {
                        log.warn("Failed to reconcile eval task {} on startup: {}",
                                taskId, taskException.getClass().getSimpleName());
                    }
                }
                if (batch.size() < batchSize) {
                    break;
                }
            }

            int orphanContainers = sweepOrphanContainersIfDockerEnabled();
            int orphanDirs = sweepOrphanStageDirectories(now, recoveryProps);

            ReconciliationSummary summary = new ReconciliationSummary(
                    recoveredSucceeded, settledAbnormal, orphanContainers, orphanDirs);
            logSummaryIfNonZero("startup reconciliation", summary);
            return summary;
        } finally {
            sweepLock.unlock();
        }
    }

    /**
     * Sweeps tasks that have exceeded {@code createdAt + timeoutSeconds + graceSeconds}, plus
     * orphaned {@code skillhub.eval.managed=true} containers and aged staging directories.
     */
    public ReconciliationSummary sweepStaleTasksAndOrphanResources() {
        sweepLock.lock();
        try {
            return executeDeadlineAndOrphanSweep();
        } finally {
            sweepLock.unlock();
        }
    }

    private ReconciliationSummary executeDeadlineAndOrphanSweep() {
        EvalProperties.RecoveryProperties recoveryProps = evalProperties.getRecovery();
        int graceSeconds = Math.max(0, recoveryProps.getGraceSeconds());
        int batchSize = Math.max(1, recoveryProps.getBatchSize());
        Instant now = Instant.now(clock);
        Instant upperCutoff = now.minusSeconds(Math.max(1L, graceSeconds));

        int recoveredSucceeded = 0;
        int settledAbnormal = 0;
        long cursorId = 0L;

        while (true) {
            List<EvalTask> batch = taskAppService.findActiveTasksCreatedBeforeBatchAfterId(
                    upperCutoff, cursorId, batchSize);
            if (batch.isEmpty()) {
                break;
            }
            cursorId = batch.get(batch.size() - 1).getId();

            for (EvalTask candidate : batch) {
                if (!isPastDeadline(candidate, now, graceSeconds)) {
                    continue;
                }
                try {
                    TaskRecoveryResult outcome = taskAppService.reconcileTaskUnderLock(
                            candidate.getId(),
                            true,
                            graceSeconds,
                            DEADLINE_SWEEP_REASON
                    );
                    if (!outcome.transitioned()) {
                        continue;
                    }
                    if (outcome.recoveredToSucceeded()) {
                        recoveredSucceeded++;
                    } else {
                        settledAbnormal++;
                    }
                    cleanupExternalResourcesForSettledTask(outcome);
                } catch (RuntimeException taskException) {
                    log.warn("Failed to sweep expired eval task {}: {}",
                            candidate.getId(), taskException.getClass().getSimpleName());
                }
            }
            if (batch.size() < batchSize) {
                break;
            }
        }

        int orphanContainers = sweepOrphanContainersIfDockerEnabled();
        int orphanDirs = sweepOrphanStageDirectories(now, recoveryProps);

        ReconciliationSummary summary = new ReconciliationSummary(
                recoveredSucceeded, settledAbnormal, orphanContainers, orphanDirs);
        logSummaryIfNonZero("periodic lifecycle sweep", summary);
        return summary;
    }

    private void cleanupExternalResourcesForSettledTask(TaskRecoveryResult outcome) {
        orchestrator.forceAbortTaskExecution(outcome.taskId(), outcome.runtimeType());
        if (DockerOpenCodeEvalRunner.isManagedDockerIdentifier(outcome.containerId())) {
            DockerOpenCodeEvalRunner.forceRemoveContainer(
                    evalProperties.getDocker().getBinary(), outcome.containerId());
        }
    }

    private int sweepOrphanContainersIfDockerEnabled() {
        if (!evalProperties.getDocker().isEnabled()) {
            return 0;
        }
        return DockerOpenCodeEvalRunner.sweepOrphanManagedContainers(
                evalProperties.getDocker().getBinary(),
                this::isTaskActiveInMemoryOrDatabase
        );
    }

    private int sweepOrphanStageDirectories(Instant now,
                                            EvalProperties.RecoveryProperties recoveryProps) {
        int minAgeSeconds = Math.max(1, recoveryProps.getOrphanStageMinAgeSeconds());
        Instant stageCutoff = now.minusSeconds(minAgeSeconds);
        return stageExtractor.sweepOrphanStageDirectories(
                stageCutoff,
                this::isTaskActiveInMemoryOrDatabase
        );
    }

    private boolean isTaskActiveInMemoryOrDatabase(Long taskId) {
        return orchestrator.isTaskActiveInCurrentProcess(taskId)
                || taskAppService.isTaskActiveInDatabase(taskId);
    }

    private static boolean isPastDeadline(EvalTask task, Instant now, int graceSeconds) {
        Instant deadline = task.getCreatedAt()
                .plusSeconds((long) Math.max(1, task.getTimeoutSeconds()) + Math.max(0, graceSeconds));
        return !now.isBefore(deadline);
    }

    private static void logSummaryIfNonZero(String phase, ReconciliationSummary summary) {
        if (summary.totalSettledTasks() > 0
                || summary.orphanContainersRemoved() > 0
                || summary.orphanStageDirsRemoved() > 0) {
            log.info("Eval {} completed: recoveredSucceeded={}, settledAbnormal={}, "
                            + "orphanContainersRemoved={}, orphanStageDirsRemoved={}",
                    phase,
                    summary.tasksRecoveredToSucceeded(),
                    summary.tasksSettledAbnormal(),
                    summary.orphanContainersRemoved(),
                    summary.orphanStageDirsRemoved());
        }
    }
}
