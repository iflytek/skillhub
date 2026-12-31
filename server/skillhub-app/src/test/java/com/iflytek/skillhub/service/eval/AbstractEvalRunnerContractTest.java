package com.iflytek.skillhub.service.eval;

import com.iflytek.skillhub.domain.eval.EvalDataset;
import com.iflytek.skillhub.domain.eval.EvalLogChunk;
import com.iflytek.skillhub.domain.eval.EvalReport;
import com.iflytek.skillhub.domain.eval.EvalRunner;
import com.iflytek.skillhub.domain.eval.EvalRunnerHandle;
import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.domain.eval.EvalTaskStatus;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Shared asynchronous contract test suite verifying that any {@link EvalRunner} implementation
 * honors the non-blocking {@code submit -> poll status -> readLog / readReport / cancel / release}
 * protocol required by both recorded replay and Docker container sandboxes.
 */
public abstract class AbstractEvalRunnerContractTest {

    protected abstract EvalRunner createRunner();

    protected abstract EvalRunner createSlowRunnerForCancellation();

    protected abstract EvalDataset prepareFrozenDataset(Long datasetId);

    protected abstract EvalTask prepareRunningTask(Long taskId, Long datasetId);

    @Test
    void submitPollsToSucceededProducesReportAndStreamsUtf8LogsAfterRelease() throws InterruptedException {
        EvalRunner runner = createRunner();
        EvalDataset dataset = prepareFrozenDataset(101L);
        EvalTask task = prepareRunningTask(201L, dataset.getId());

        EvalRunnerHandle handle = runner.submit(task, dataset);
        assertThat(handle.taskId()).isEqualTo(task.getId());
        assertThat(handle.executionId()).isNotBlank();
        assertThat(handle.runtimeType()).isEqualTo(runner.runtimeType());

        EvalTaskStatus terminal = awaitRunnerTerminalStatus(runner, task.getId(), 5_000L);
        assertThat(terminal).isEqualTo(EvalTaskStatus.SUCCEEDED);

        EvalReport report = runner.readReport(task.getId()).orElseThrow();
        assertThat(report.getTaskId()).isEqualTo(task.getId());
        assertThat(report.totalCount()).isEqualTo(dataset.getCaseCount());

        // Release in-memory state and verify persisted logs still stream accurately across 7-byte UTF-8 slices
        runner.release(task.getId());

        StringBuilder assembledLog = new StringBuilder();
        long offset = 0L;
        int guard = 0;
        while (guard++ < 1_000) {
            EvalLogChunk chunk = runner.readLog(task.getId(), offset, 7);
            assertThat(chunk.offset()).isEqualTo(offset);
            assembledLog.append(chunk.content());
            offset = chunk.nextOffset();
            if (chunk.eof()) {
                break;
            }
        }
        assertThat(assembledLog.toString()).isNotBlank();
        assertThat(assembledLog.toString().getBytes(StandardCharsets.UTF_8).length).isEqualTo(offset);

        // Late cancel on an already-finished and released task must be a strict no-op and never overwrite logs
        runner.cancel(task.getId());
        EvalLogChunk afterLateCancel = runner.readLog(task.getId(), 0L, (int) offset + 128);
        assertThat(afterLateCancel.content()).isEqualTo(assembledLog.toString());
    }

    @Test
    void inFlightCancelTransitionsRunningTaskToCancelledFlushesLogsAndSuppressesReport() throws InterruptedException {
        EvalRunner runner = createSlowRunnerForCancellation();
        EvalDataset dataset = prepareFrozenDataset(102L);
        EvalTask task = prepareRunningTask(202L, dataset.getId());

        runner.submit(task, dataset);
        runner.cancel(task.getId());

        EvalTaskStatus terminal = awaitRunnerTerminalStatus(runner, task.getId(), 5_000L);
        assertThat(terminal).isEqualTo(EvalTaskStatus.CANCELLED);
        assertThat(runner.readReport(task.getId())).isEmpty();

        // Give async worker finally-block a brief moment to flush cancellation logs, then release memory
        Thread.sleep(50L);
        runner.release(task.getId());
        EvalLogChunk persistedCancelLog = runner.readLog(task.getId(), 0L, 4_096);
        assertThat(persistedCancelLog.content()).isNotBlank();
        assertThat(persistedCancelLog.eof()).isTrue();
    }

    protected static EvalTaskStatus awaitRunnerTerminalStatus(EvalRunner runner,
                                                              Long taskId,
                                                              long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            EvalTaskStatus current = runner.status(taskId);
            if (current.isTerminal()) {
                return current;
            }
            Thread.sleep(20L);
        }
        throw new AssertionError("Runner did not settle task " + taskId + " within " + timeoutMs + "ms");
    }
}
