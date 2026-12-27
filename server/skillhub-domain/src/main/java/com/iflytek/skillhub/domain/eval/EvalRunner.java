package com.iflytek.skillhub.domain.eval;

import java.util.Optional;

/**
 * Unified asynchronous Runner protocol decoupling task orchestration and APIs from concrete
 * execution backends (such as Docker-isolated Agent runtimes or recorded-response runners).
 *
 * <p>{@link #submit(EvalTask, EvalDataset)} starts execution asynchronously and returns an
 * {@link EvalRunnerHandle} immediately so the orchestrator can persist the execution/container ID,
 * stream live logs via {@link #readLog(Long, long, int)}, poll {@link #status(Long)} until a
 * terminal status is reached, or abort in-flight work via {@link #cancel(Long)}.
 */
public interface EvalRunner {

    /** Identifier of the Agent runtime supported by this runner implementation. */
    String runtimeType();

    /** Non-blocking submission of an evaluation task bound to a frozen dataset snapshot. */
    EvalRunnerHandle submit(EvalTask task, EvalDataset dataset);

    /** Queries the current execution status known to the runner. */
    EvalTaskStatus status(Long taskId);

    /** Requests cancellation and tears down runner-owned execution resources. */
    void cancel(Long taskId);

    /** Reads a bounded UTF-8-safe slice of execution logs starting at {@code offset}. */
    EvalLogChunk readLog(Long taskId, long offset, int maxBytes);

    /** Reads the generated report once execution and scoring complete, if available. */
    Optional<EvalReport> readReport(Long taskId);

    /**
     * Releases any in-memory runner state retained for {@code taskId} once the orchestrator
     * has durably settled the task outcome and persisted its report/logs.
     */
    default void release(Long taskId) {
    }
}
