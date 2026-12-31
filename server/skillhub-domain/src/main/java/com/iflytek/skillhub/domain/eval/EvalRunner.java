package com.iflytek.skillhub.domain.eval;

import java.util.Optional;

/**
 * Unified Runner protocol decoupling task orchestration and APIs from concrete execution
 * backends (such as Docker-isolated Agent runtimes or recorded-response regression runners).
 */
public interface EvalRunner {

    /** Identifier of the Agent runtime supported by this runner implementation. */
    String runtimeType();

    /** Submits an evaluation task bound to a frozen dataset snapshot. */
    EvalRunnerHandle submit(EvalTask task, EvalDataset dataset);

    /** Queries the current execution status known to the runner. */
    EvalTaskStatus status(Long taskId);

    /** Requests cancellation and tears down runner-owned execution resources. */
    void cancel(Long taskId);

    /** Reads a bounded slice of execution logs starting at {@code offset}. */
    EvalLogChunk readLog(Long taskId, long offset, int maxBytes);

    /** Reads the generated report once execution and scoring complete, if available. */
    Optional<EvalReport> readReport(Long taskId);
}
