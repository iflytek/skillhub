package com.iflytek.skillhub.service.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.eval.EvalCaseSpec;
import com.iflytek.skillhub.domain.eval.EvalDataset;
import com.iflytek.skillhub.domain.eval.EvalDatasetSpec;
import com.iflytek.skillhub.domain.eval.EvalLogChunk;
import com.iflytek.skillhub.domain.eval.EvalReport;
import com.iflytek.skillhub.domain.eval.EvalRuleSpec;
import com.iflytek.skillhub.domain.eval.EvalRuleType;
import com.iflytek.skillhub.domain.eval.EvalRunner;
import com.iflytek.skillhub.domain.eval.EvalRunnerHandle;
import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.domain.eval.EvalTaskStatus;
import com.iflytek.skillhub.domain.eval.service.EvalDatasetValidator;
import com.iflytek.skillhub.domain.eval.service.EvalRuleEvaluator;
import com.iflytek.skillhub.domain.eval.service.EvalRuleEvaluator.EvaluationSummary;
import com.iflytek.skillhub.storage.ObjectStorageService;
import jakarta.annotation.PreDestroy;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Asynchronous deterministic recorded-response {@link EvalRunner} ({@code runtimeType = "recorded"})
 * traversing the exact same frozen-snapshot loading, log/trajectory persistence, and
 * {@link EvalRuleEvaluator} scoring pipeline without requiring external API keys or Docker.
 *
 * <p>Persists execution logs to {@link ObjectStorageService} on every terminal outcome (including
 * cancellation and failure) and bounds in-memory state via explicit {@link #release(Long)} plus
 * FIFO terminal-entry eviction.
 */
public class RecordedEvalRunner implements EvalRunner, AutoCloseable {

    public static final String RUNTIME_TYPE = "recorded";
    public static final int MAX_RETAINED_TERMINAL_STATES = 256;
    private static final int DEFAULT_MAX_LOG_READ_BYTES = 65_536;

    private static final class RunState {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final StringBuffer logBuffer = new StringBuffer();
        final AtomicReference<Future<?>> workerFuture = new AtomicReference<>();
        volatile EvalTaskStatus status = EvalTaskStatus.RUNNING;
        int flushedChars = -1;
        volatile EvalReport report;
        volatile boolean reportConsumed = false;
    }

    private final ObjectStorageService objectStorageService;
    private final EvalDatasetValidator datasetValidator;
    private final EvalRuleEvaluator ruleEvaluator;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final int maxDatasetBytes;
    private final int maxLogReadBytes;
    private final int maxRetainedTerminalStates;
    private final ExecutorService runnerWorkers;

    private final Map<Long, RunState> states = new ConcurrentHashMap<>();
    private final ConcurrentLinkedDeque<Long> terminalEvictionQueue = new ConcurrentLinkedDeque<>();
    private final Map<String, String> recordedCaseOutputs = new ConcurrentHashMap<>();
    private volatile long simulatedStepDelayMs = 0L;

    public RecordedEvalRunner(ObjectStorageService objectStorageService,
                              EvalDatasetValidator datasetValidator,
                              EvalRuleEvaluator ruleEvaluator,
                              ObjectMapper objectMapper,
                              Clock clock,
                              int maxDatasetBytes,
                              int maxLogReadBytes) {
        this(objectStorageService, datasetValidator, ruleEvaluator, objectMapper, clock,
                maxDatasetBytes, maxLogReadBytes, MAX_RETAINED_TERMINAL_STATES);
    }

    public RecordedEvalRunner(ObjectStorageService objectStorageService,
                              EvalDatasetValidator datasetValidator,
                              EvalRuleEvaluator ruleEvaluator,
                              ObjectMapper objectMapper,
                              Clock clock,
                              int maxDatasetBytes,
                              int maxLogReadBytes,
                              int maxRetainedTerminalStates) {
        this.objectStorageService = objectStorageService;
        this.datasetValidator = datasetValidator;
        this.ruleEvaluator = ruleEvaluator;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.maxDatasetBytes = maxDatasetBytes > 0
                ? maxDatasetBytes
                : EvalDatasetValidator.DEFAULT_MAX_DATASET_BYTES;
        this.maxLogReadBytes = maxLogReadBytes > 0 ? maxLogReadBytes : DEFAULT_MAX_LOG_READ_BYTES;
        this.maxRetainedTerminalStates = Math.max(1, maxRetainedTerminalStates);
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                4,
                8,
                30L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(256),
                runnable -> {
                    Thread thread = new Thread(runnable, "recorded-eval-runner");
                    thread.setDaemon(true);
                    return thread;
                }
        );
        pool.allowCoreThreadTimeOut(true);
        this.runnerWorkers = pool;
    }

    /** Registers a deterministic recorded Agent output for a specific {@code caseId} in tests. */
    public void registerCaseOutput(String caseId, String recordedOutput) {
        recordedCaseOutputs.put(caseId, recordedOutput);
    }

    /** Configures an artificial per-case delay (in ms) for testing async cancellation and timeouts. */
    public void setSimulatedStepDelayMs(long delayMs) {
        this.simulatedStepDelayMs = Math.max(0L, delayMs);
    }

    public void resetFixtures() {
        recordedCaseOutputs.clear();
        simulatedStepDelayMs = 0L;
    }

    public int retainedStateCount() {
        return states.size();
    }

    @Override
    public String runtimeType() {
        return RUNTIME_TYPE;
    }

    @Override
    public EvalRunnerHandle submit(EvalTask task, EvalDataset dataset) {
        Objects.requireNonNull(task, "task must not be null");
        Objects.requireNonNull(dataset, "dataset must not be null");
        Long taskId = Objects.requireNonNull(task.getId(), "task.id must not be null");
        if (!dataset.isFrozen() || dataset.getSnapshotUri() == null) {
            throw new IllegalArgumentException("Dataset must be frozen before runner submission");
        }

        RunState state = states.compute(taskId, (id, existing) -> {
            RunState fresh = new RunState();
            if (existing != null && existing.cancelled.get()) {
                fresh.cancelled.set(true);
            }
            return fresh;
        });

        Instant submittedAt = Instant.now(clock);
        String executionId = "recorded-exec-" + taskId;
        state.logBuffer.append("[recorded-runner] accepted task=").append(taskId)
                .append(" skill=").append(task.getSkillId())
                .append(" version=").append(task.getSkillVersion())
                .append(" dataset=").append(dataset.getId()).append('\n');

        Future<?> future = runnerWorkers.submit(() -> runAsync(taskId, dataset.getSnapshotUri(), state));
        state.workerFuture.set(future);
        if (state.cancelled.get()) {
            future.cancel(true);
        }
        return new EvalRunnerHandle(taskId, executionId, RUNTIME_TYPE, submittedAt);
    }

    private void runAsync(Long taskId, String snapshotUri, RunState state) {
        String logKey = "eval/tasks/" + taskId + "/run.log";
        try {
            if (state.cancelled.get()) {
                state.logBuffer.append("[recorded-runner] cancelled before execution start\n");
                state.status = EvalTaskStatus.CANCELLED;
                return;
            }

            EvalDatasetSpec spec = loadFrozenDatasetSpec(snapshotUri);
            Map<String, String> outputsByCase = new LinkedHashMap<>();
            List<Map<String, Object>> trajectoryEvents = new ArrayList<>();

            for (EvalCaseSpec caseSpec : spec.cases()) {
                if (state.cancelled.get() || Thread.currentThread().isInterrupted()) {
                    state.logBuffer.append("[recorded-runner] cancelled before case ")
                            .append(caseSpec.caseId()).append('\n');
                    state.status = EvalTaskStatus.CANCELLED;
                    return;
                }
                if (simulatedStepDelayMs > 0L) {
                    try {
                        Thread.sleep(simulatedStepDelayMs);
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        state.cancelled.set(true);
                        state.logBuffer.append("[recorded-runner] interrupted during case ")
                                .append(caseSpec.caseId()).append('\n');
                        state.status = EvalTaskStatus.CANCELLED;
                        return;
                    }
                }
                if (state.cancelled.get()) {
                    state.logBuffer.append("[recorded-runner] cancelled after step for case ")
                            .append(caseSpec.caseId()).append('\n');
                    state.status = EvalTaskStatus.CANCELLED;
                    return;
                }

                String output = resolveRecordedOutput(caseSpec);
                outputsByCase.put(caseSpec.caseId(), output);
                state.logBuffer.append("[case ").append(caseSpec.caseId())
                        .append("] executed recorded step\n");
                trajectoryEvents.add(Map.of(
                        "caseId", caseSpec.caseId(),
                        "runtime", RUNTIME_TYPE,
                        "action", "skill.execute.recorded",
                        "timestamp", Instant.now(clock).toString()
                ));
            }

            String trajectoryKey = "eval/tasks/" + taskId + "/trajectory.json";
            byte[] trajectoryBytes = serializeTrajectory(taskId, trajectoryEvents);
            objectStorageService.putObject(
                    trajectoryKey,
                    new ByteArrayInputStream(trajectoryBytes),
                    trajectoryBytes.length,
                    "application/json"
            );

            state.logBuffer.append("[recorded-runner] finished cases=")
                    .append(spec.cases().size()).append('\n');
            flushLogToStorage(logKey, state);

            EvaluationSummary summary = ruleEvaluator.evaluateAll(spec, outputsByCase);
            state.report = EvalReport.create(
                    taskId,
                    summary.caseResults(),
                    summary.overallScore(),
                    logKey,
                    trajectoryKey,
                    Instant.now(clock)
            );
            state.status = EvalTaskStatus.SUCCEEDED;
        } catch (RuntimeException exception) {
            state.logBuffer.append("[recorded-runner] execution failed\n");
            state.status = state.cancelled.get() ? EvalTaskStatus.CANCELLED : EvalTaskStatus.FAILED;
        } finally {
            flushLogToStorage(logKey, state);
            recordTerminalForEviction(taskId);
        }
    }

    @Override
    public EvalTaskStatus status(Long taskId) {
        RunState state = states.get(taskId);
        return state == null ? EvalTaskStatus.PENDING : state.status;
    }

    @Override
    public void cancel(Long taskId) {
        RunState state = states.get(taskId);
        if (state == null || state.status.isTerminal()) {
            return;
        }
        if (state.cancelled.compareAndSet(false, true)) {
            state.logBuffer.append("[recorded-runner] cancellation requested\n");
        }
        state.status = EvalTaskStatus.CANCELLED;
        Future<?> future = state.workerFuture.get();
        if (future != null) {
            future.cancel(true);
        }
        flushLogToStorage("eval/tasks/" + taskId + "/run.log", state);
        recordTerminalForEviction(taskId);
    }

    @Override
    public EvalLogChunk readLog(Long taskId, long offset, int maxBytes) {
        long safeOffset = Math.max(0L, offset);
        int effectiveMax = maxBytes <= 0
                ? DEFAULT_MAX_LOG_READ_BYTES
                : Math.min(maxBytes, maxLogReadBytes);

        RunState state = states.get(taskId);
        if (state != null) {
            byte[] allBytes = state.logBuffer.toString().getBytes(StandardCharsets.UTF_8);
            boolean complete = state.status.isTerminal();
            if (safeOffset >= allBytes.length) {
                return new EvalLogChunk(taskId, "", allBytes.length, allBytes.length, complete);
            }
            int start = (int) safeOffset;
            int rawLen = Math.min(effectiveMax, allBytes.length - start);
            int len = alignUtf8SliceLength(allBytes, start, rawLen);
            String slice = new String(allBytes, start, len, StandardCharsets.UTF_8);
            long nextOffset = start + len;
            return new EvalLogChunk(taskId, slice, start, nextOffset, nextOffset >= allBytes.length && complete);
        }

        return readStoredLogSlice(objectStorageService, taskId, "eval/tasks/" + taskId + "/run.log",
                safeOffset, effectiveMax, true);
    }

    @Override
    public Optional<EvalReport> readReport(Long taskId) {
        RunState state = states.get(taskId);
        if (state == null) {
            return Optional.empty();
        }
        EvalReport currentReport = state.report;
        if (currentReport != null) {
            state.reportConsumed = true;
        }
        return Optional.ofNullable(currentReport);
    }

    @Override
    public void release(Long taskId) {
        RunState removed = states.remove(taskId);
        if (removed != null) {
            flushLogToStorage("eval/tasks/" + taskId + "/run.log", removed);
            terminalEvictionQueue.remove(taskId);
        }
    }

    @Override
    @PreDestroy
    public void close() {
        runnerWorkers.shutdownNow();
    }

    /**
     * Streams at most {@code maxBytes + 1} bytes from {@code logKey} starting at {@code offset}
     * so arbitrarily large log objects (> 4 MiB) are sliced without truncation, heap spikes,
     * premature {@code eof = true}, or broken multi-byte UTF-8 boundaries.
     */
    public static EvalLogChunk readStoredLogSlice(ObjectStorageService storage,
                                                  Long taskId,
                                                  String logKey,
                                                  long offset,
                                                  int maxBytes,
                                                  boolean taskTerminal) {
        long safeOffset = Math.max(0L, offset);
        if (logKey == null || !storage.exists(logKey)) {
            return new EvalLogChunk(taskId, "", 0L, 0L, taskTerminal);
        }
        try (InputStream stream = storage.getObject(logKey)) {
            long skipped = skipFully(stream, safeOffset);
            if (skipped < safeOffset) {
                return new EvalLogChunk(taskId, "", skipped, skipped, taskTerminal);
            }
            byte[] probe = stream.readNBytes(maxBytes + 1);
            if (probe.length == 0) {
                return new EvalLogChunk(taskId, "", safeOffset, safeOffset, taskTerminal);
            }
            boolean hasMoreInObject = probe.length > maxBytes;
            int candidateLen = Math.min(probe.length, maxBytes);
            int alignedLen = hasMoreInObject
                    ? alignTrailingUtf8Length(probe, candidateLen)
                    : candidateLen;
            String slice = new String(probe, 0, alignedLen, StandardCharsets.UTF_8);
            long nextOffset = safeOffset + alignedLen;
            boolean eof = !hasMoreInObject && (alignedLen == probe.length) && taskTerminal;
            return new EvalLogChunk(taskId, slice, safeOffset, nextOffset, eof);
        } catch (IOException exception) {
            return new EvalLogChunk(taskId, "", 0L, 0L, taskTerminal);
        }
    }

    static int alignUtf8SliceLength(byte[] bytes, int start, int len) {
        int end = start + len;
        if (len <= 0 || end >= bytes.length) {
            return len;
        }
        int adjustedEnd = end;
        while (adjustedEnd > start && (bytes[adjustedEnd] & 0xC0) == 0x80) {
            adjustedEnd--;
        }
        return adjustedEnd > start ? (adjustedEnd - start) : len;
    }

    private static int alignTrailingUtf8Length(byte[] probe, int candidateLen) {
        return alignUtf8SliceLength(probe, 0, candidateLen);
    }

    private static long skipFully(InputStream stream, long bytesToSkip) throws IOException {
        long remaining = bytesToSkip;
        byte[] discard = new byte[8_192];
        while (remaining > 0) {
            long skipped = stream.skip(remaining);
            if (skipped > 0) {
                remaining -= skipped;
                continue;
            }
            int read = stream.read(discard, 0, (int) Math.min(discard.length, remaining));
            if (read < 0) {
                break;
            }
            remaining -= read;
        }
        return bytesToSkip - remaining;
    }

    private void flushLogToStorage(String logKey, RunState state) {
        synchronized (state) {
            String snapshot = state.logBuffer.toString();
            if (snapshot.isEmpty() || snapshot.length() == state.flushedChars) {
                return;
            }
            try {
                byte[] logBytes = snapshot.getBytes(StandardCharsets.UTF_8);
                objectStorageService.putObject(
                        logKey,
                        new ByteArrayInputStream(logBytes),
                        logBytes.length,
                        "text/plain; charset=utf-8"
                );
                state.flushedChars = snapshot.length();
            } catch (RuntimeException ignored) {
                // best-effort log flush
            }
        }
    }

    private void recordTerminalForEviction(Long taskId) {
        terminalEvictionQueue.addLast(taskId);
        int hardCeiling = maxRetainedTerminalStates * 2;
        int deferredChecks = 0;
        while (terminalEvictionQueue.size() > maxRetainedTerminalStates) {
            Long oldest = terminalEvictionQueue.pollFirst();
            if (oldest == null) {
                break;
            }
            RunState candidate = states.get(oldest);
            if (candidate == null) {
                continue;
            }
            boolean awaitingReportRead = candidate.status == EvalTaskStatus.SUCCEEDED && !candidate.reportConsumed;
            if (awaitingReportRead
                    && terminalEvictionQueue.size() + 1 <= hardCeiling
                    && deferredChecks < maxRetainedTerminalStates) {
                terminalEvictionQueue.addLast(oldest);
                deferredChecks++;
                continue;
            }
            if (candidate.status.isTerminal()) {
                states.remove(oldest, candidate);
            }
        }
    }

    private EvalDatasetSpec loadFrozenDatasetSpec(String snapshotUri) {
        try (InputStream stream = objectStorageService.getObject(snapshotUri)) {
            byte[] bytes = stream.readNBytes(maxDatasetBytes + 1);
            if (bytes.length > maxDatasetBytes) {
                throw new IllegalStateException("Frozen dataset snapshot exceeds configured byte budget");
            }
            return datasetValidator.parseAndValidate(new String(bytes, StandardCharsets.UTF_8), maxDatasetBytes);
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to read frozen dataset snapshot " + snapshotUri, exception);
        }
    }

    private String resolveRecordedOutput(EvalCaseSpec caseSpec) {
        String custom = recordedCaseOutputs.get(caseSpec.caseId());
        if (custom != null) {
            return custom;
        }
        EvalRuleSpec rule = caseSpec.rule();
        if (rule.type() == EvalRuleType.JSON_FIELD && rule.field() != null) {
            return buildNestedJson(rule.field(), rule.expected());
        }
        return rule.expected() == null ? "" : rule.expected();
    }

    private String buildNestedJson(String fieldPath, String value) {
        String[] segments = fieldPath.trim().split("\\.");
        Object current = value;
        for (int index = segments.length - 1; index >= 0; index--) {
            current = Map.of(segments[index], current);
        }
        try {
            return objectMapper.writeValueAsString(current);
        } catch (IOException exception) {
            return "{}";
        }
    }

    private byte[] serializeTrajectory(Long taskId, List<Map<String, Object>> events) {
        try {
            return objectMapper.writerWithDefaultPrettyPrinter()
                    .writeValueAsBytes(Map.of("taskId", taskId, "events", events));
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to serialize recorded trajectory", exception);
        }
    }
}
