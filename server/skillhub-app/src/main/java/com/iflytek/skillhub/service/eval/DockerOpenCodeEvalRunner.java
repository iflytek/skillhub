package com.iflytek.skillhub.service.eval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.config.EvalProperties;
import com.iflytek.skillhub.domain.eval.EvalDataset;
import com.iflytek.skillhub.domain.eval.EvalDatasetSpec;
import com.iflytek.skillhub.domain.eval.EvalLogChunk;
import com.iflytek.skillhub.domain.eval.EvalReport;
import com.iflytek.skillhub.domain.eval.EvalRunner;
import com.iflytek.skillhub.domain.eval.EvalRunnerHandle;
import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.domain.eval.EvalTaskStatus;
import com.iflytek.skillhub.domain.eval.service.EvalDatasetValidator;
import com.iflytek.skillhub.domain.eval.service.EvalRuleEvaluator;
import com.iflytek.skillhub.domain.eval.service.EvalRuleEvaluator.EvaluationSummary;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.service.eval.EvalAgentLlmGateway.GatewayReply;
import com.iflytek.skillhub.service.eval.SkillStageExtractor.StagedTaskInput;
import com.iflytek.skillhub.storage.ObjectStorageService;
import jakarta.annotation.PreDestroy;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Container-isolated {@link EvalRunner} ({@code runtimeType = "opencode"}) executing real OpenCode
 * Agent sessions inside one-shot hardened Docker sandboxes.
 *
 * <p>Enforces 5-dimensional isolation on every task container:
 * <ul>
 *   <li>Network: {@code --network none} (zero external/internal sockets; LLM calls traverse a
 *       bounded host-controlled stdio frame channel with zero upstream keys inside the container)</li>
 *   <li>Filesystem: {@code --read-only} rootfs, {@code :ro} staged Skill &amp; frozen dataset mount,
 *       size-capped {@code tmpfs} scratch mounts ({@code /workspace}, {@code /tmp})</li>
 *   <li>Processes &amp; Privileges: {@code --cap-drop ALL}, {@code --security-opt no-new-privileges},
 *       {@code --pids-limit}, non-root {@code 10001:10001}</li>
 *   <li>Resources: {@code --cpus}, {@code --memory}, {@code --memory-swap} (swap expansion disabled)</li>
 *   <li>Lifecycle cleanup: forced {@code docker rm -f} and staging-dir wipe on completion, timeout,
 *       cancellation, or fatal {@link Throwable}</li>
 * </ul>
 */
public class DockerOpenCodeEvalRunner implements EvalRunner, AutoCloseable {

    public static final String RUNTIME_TYPE = "opencode";
    public static final int MAX_RETAINED_TERMINAL_STATES = 256;
    private static final Logger log = LoggerFactory.getLogger(DockerOpenCodeEvalRunner.class);
    private static final String FRAME_PREFIX = "@@SKILLHUB_EVAL@@ ";
    private static final int MAX_FRAME_LINE_BYTES = 6 * 1024 * 1024;
    private static final int MAX_IN_MEMORY_LOG_CHARS = 2 * 1024 * 1024;
    private static final int INCREMENTAL_LOG_FLUSH_CASE_STRIDE = 10;
    private static final long INCREMENTAL_LOG_FLUSH_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final Pattern HEX_CONTAINER_ID_PATTERN = Pattern.compile("^[0-9a-f]{12,64}$");
    private static final Pattern MANAGED_CONTAINER_NAME_PATTERN =
            Pattern.compile("^skillhub-eval-[1-9][0-9]*-[0-9a-f]{8}$");
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private static final class DockerRunState {
        final String containerId;
        final Path stageRootDir;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final StringBuffer logBuffer = new StringBuffer();
        final AtomicReference<Process> startProcess = new AtomicReference<>();
        final AtomicReference<Future<?>> workerFuture = new AtomicReference<>();
        volatile EvalTaskStatus status = EvalTaskStatus.RUNNING;
        int flushedChars = -1;
        volatile long lastFlushNanos = System.nanoTime();
        volatile EvalReport report;
        volatile boolean reportConsumed = false;

        DockerRunState(String containerId, Path stageRootDir) {
            this.containerId = containerId;
            this.stageRootDir = stageRootDir;
        }

        void appendLogLine(String line) {
            if (line == null) {
                return;
            }
            synchronized (logBuffer) {
                if (logBuffer.length() >= MAX_IN_MEMORY_LOG_CHARS) {
                    return;
                }
                int remaining = MAX_IN_MEMORY_LOG_CHARS - logBuffer.length();
                String normalized = line.endsWith("\n") ? line : (line + "\n");
                if (normalized.length() <= remaining) {
                    logBuffer.append(normalized);
                } else {
                    logBuffer.append(normalized, 0, remaining);
                }
            }
        }
    }

    private final SkillRepository skillRepository;
    private final SkillStageExtractor stageExtractor;
    private final EvalAgentLlmGateway agentLlmGateway;
    private final ObjectStorageService objectStorageService;
    private final EvalDatasetValidator datasetValidator;
    private final EvalRuleEvaluator ruleEvaluator;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final EvalProperties evalProperties;
    private final int maxRetainedTerminalStates;
    private final ExecutorService runnerWorkers;

    private final Map<Long, DockerRunState> states = new ConcurrentHashMap<>();
    private final ConcurrentLinkedDeque<Long> terminalEvictionQueue = new ConcurrentLinkedDeque<>();
    private volatile long simulatedStepDelayMs = 0L;

    public DockerOpenCodeEvalRunner(SkillRepository skillRepository,
                                    SkillStageExtractor stageExtractor,
                                    EvalAgentLlmGateway agentLlmGateway,
                                    ObjectStorageService objectStorageService,
                                    EvalDatasetValidator datasetValidator,
                                    EvalRuleEvaluator ruleEvaluator,
                                    ObjectMapper objectMapper,
                                    Clock clock,
                                    EvalProperties evalProperties) {
        this(skillRepository, stageExtractor, agentLlmGateway, objectStorageService,
                datasetValidator, ruleEvaluator, objectMapper, clock, evalProperties,
                MAX_RETAINED_TERMINAL_STATES);
    }

    public DockerOpenCodeEvalRunner(SkillRepository skillRepository,
                                    SkillStageExtractor stageExtractor,
                                    EvalAgentLlmGateway agentLlmGateway,
                                    ObjectStorageService objectStorageService,
                                    EvalDatasetValidator datasetValidator,
                                    EvalRuleEvaluator ruleEvaluator,
                                    ObjectMapper objectMapper,
                                    Clock clock,
                                    EvalProperties evalProperties,
                                    int maxRetainedTerminalStates) {
        this.skillRepository = skillRepository;
        this.stageExtractor = stageExtractor;
        this.agentLlmGateway = agentLlmGateway;
        this.objectStorageService = objectStorageService;
        this.datasetValidator = datasetValidator;
        this.ruleEvaluator = ruleEvaluator;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.evalProperties = evalProperties;
        this.maxRetainedTerminalStates = Math.max(1, maxRetainedTerminalStates);

        AtomicInteger threadId = new AtomicInteger(1);
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                4,
                8,
                30L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(256),
                runnable -> {
                    Thread thread = new Thread(runnable, "docker-eval-runner-" + threadId.getAndIncrement());
                    thread.setDaemon(true);
                    return thread;
                }
        );
        pool.allowCoreThreadTimeOut(true);
        this.runnerWorkers = pool;
    }

    /** Optional per-LLM-turn delay used only by contract tests exercising in-flight cancellation. */
    public void setSimulatedStepDelayMs(long delayMs) {
        this.simulatedStepDelayMs = Math.max(0L, delayMs);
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
            throw new IllegalArgumentException("Dataset must be frozen before Docker runner submission");
        }

        Skill skill = skillRepository.findById(task.getSkillId())
                .orElseThrow(() -> new DomainNotFoundException("error.skill.notFound", task.getSkillId()));
        String skillSlug = skill.getSlug();

        EvalProperties.DockerProperties dockerProps = evalProperties.getDocker();
        int perCaseTimeout = Math.min(
                Math.max(5, task.getTimeoutSeconds()),
                Math.max(5, dockerProps.getPerCaseTimeoutSeconds())
        );

        StagedTaskInput staged = stageExtractor.stageTaskInput(
                task,
                skillSlug,
                dataset,
                evalProperties.getLlm().getModel(),
                perCaseTimeout,
                evalProperties.getLlm().getTimeoutSeconds()
        );

        String containerId = null;
        try {
            containerId = createIsolatedContainer(taskId, staged.inputMountDir(), dockerProps);
            DockerRunState state = new DockerRunState(containerId, staged.taskStageRoot());
            state.appendLogLine("[docker-runner] created isolated container=" + shortContainerId(containerId)
                    + " image=" + dockerProps.getImage()
                    + " network=none readOnly=true capDrop=ALL pidsLimit=" + dockerProps.getPidsLimit());
            states.put(taskId, state);

            String createdContainerId = containerId;
            Future<?> future = runnerWorkers.submit(() ->
                    runContainerLifecycle(taskId, createdContainerId, skillSlug, dataset.getSnapshotUri(), state));
            state.workerFuture.set(future);
            return new EvalRunnerHandle(taskId, containerId, RUNTIME_TYPE, Instant.now(clock));
        } catch (RuntimeException exception) {
            if (containerId != null) {
                forceRemoveContainer(containerId);
            }
            stageExtractor.cleanupStageDirectory(staged.taskStageRoot());
            states.remove(taskId);
            throw exception;
        }
    }

    @Override
    public EvalTaskStatus status(Long taskId) {
        DockerRunState state = states.get(taskId);
        return state == null ? EvalTaskStatus.PENDING : state.status;
    }

    @Override
    public void cancel(Long taskId) {
        DockerRunState state = states.get(taskId);
        if (state == null || state.status.isTerminal() || state.report != null) {
            return;
        }
        if (state.cancelled.compareAndSet(false, true)) {
            state.appendLogLine("[docker-runner] cancellation requested; destroying container "
                    + shortContainerId(state.containerId));
        }
        try {
            Future<?> future = state.workerFuture.get();
            if (future != null) {
                future.cancel(true);
            }
            Process proc = state.startProcess.get();
            if (proc != null) {
                proc.destroyForcibly();
            }
            forceRemoveContainer(state.containerId);
            stageExtractor.cleanupStageDirectory(state.stageRootDir);
            flushLogToStorage("eval/tasks/" + taskId + "/run.log", state);
        } catch (RuntimeException cleanupException) {
            log.warn("Unexpected cleanup error while cancelling eval task {}: {}",
                    taskId, cleanupException.getClass().getSimpleName());
        } finally {
            if (!state.status.isTerminal() && state.report == null) {
                state.status = EvalTaskStatus.CANCELLED;
                recordTerminalForEviction(taskId);
            }
        }
    }

    @Override
    public EvalLogChunk readLog(Long taskId, long offset, int maxBytes) {
        long safeOffset = Math.max(0L, offset);
        int ceiling = evalProperties.getMaxLogReadBytes() > 0 ? evalProperties.getMaxLogReadBytes() : 65_536;
        int effectiveMax = maxBytes <= 0 ? ceiling : Math.min(maxBytes, ceiling);

        DockerRunState state = states.get(taskId);
        if (state != null) {
            byte[] allBytes = state.logBuffer.toString().getBytes(StandardCharsets.UTF_8);
            boolean complete = state.status.isTerminal();
            if (safeOffset >= allBytes.length) {
                return new EvalLogChunk(taskId, "", allBytes.length, allBytes.length, complete);
            }
            int start = (int) safeOffset;
            int rawLen = Math.min(effectiveMax, allBytes.length - start);
            int len = RecordedEvalRunner.alignUtf8SliceLength(allBytes, start, rawLen);
            String slice = new String(allBytes, start, len, StandardCharsets.UTF_8);
            long nextOffset = start + len;
            return new EvalLogChunk(taskId, slice, start, nextOffset, nextOffset >= allBytes.length && complete);
        }

        return RecordedEvalRunner.readStoredLogSlice(
                objectStorageService, taskId, "eval/tasks/" + taskId + "/run.log",
                safeOffset, effectiveMax, true);
    }

    @Override
    public Optional<EvalReport> readReport(Long taskId) {
        DockerRunState state = states.get(taskId);
        if (state == null) {
            return Optional.empty();
        }
        EvalReport current = state.report;
        if (current != null) {
            state.reportConsumed = true;
        }
        return Optional.ofNullable(current);
    }

    @Override
    public void release(Long taskId) {
        DockerRunState removed = states.remove(taskId);
        if (removed != null) {
            if (removed.status.isTerminal()) {
                stageExtractor.cleanupStageDirectory(removed.stageRootDir);
            }
            flushLogToStorage("eval/tasks/" + taskId + "/run.log", removed);
            terminalEvictionQueue.remove(taskId);
        }
    }

    /** Removes a managed Docker container by ID (used both in normal teardown and crash reconciliation). */
    public void forceRemoveContainer(String containerId) {
        forceRemoveContainer(evalProperties.getDocker().getBinary(), containerId);
    }

    /**
     * Validates that {@code identifier} is a safe Docker hex container ID or managed evaluation
     * container name (preventing CLI flag injection or accidental calls on synthetic IDs).
     */
    public static boolean isManagedDockerIdentifier(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return false;
        }
        String trimmed = identifier.trim();
        return HEX_CONTAINER_ID_PATTERN.matcher(trimmed).matches()
                || MANAGED_CONTAINER_NAME_PATTERN.matcher(trimmed).matches();
    }

    public static boolean forceRemoveContainer(String dockerBinary, String containerId) {
        if (!isManagedDockerIdentifier(containerId)) {
            return false;
        }
        String bin = (dockerBinary == null || dockerBinary.isBlank()) ? "docker" : dockerBinary.trim();
        String target = containerId.trim();
        try {
            Process proc = new ProcessBuilder(bin, "rm", "-f", target)
                    .redirectErrorStream(true)
                    .start();
            proc.getInputStream().transferTo(OutputStream.nullOutputStream());
            if (!proc.waitFor(15, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                return false;
            }
            boolean removed = proc.exitValue() == 0;
            awaitContainerRemoved(bin, target, 5_000L);
            return removed;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException | RuntimeException exception) {
            log.debug("Docker container cleanup ignored for {}: {}",
                    shortContainerId(containerId), exception.getMessage());
            return false;
        }
    }

    private static void awaitContainerRemoved(String dockerBinary,
                                              String containerId,
                                              long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(100L, timeoutMs));
        while (System.nanoTime() < deadline) {
            try {
                Process inspect = new ProcessBuilder(dockerBinary, "inspect", "--format", "{{.Id}}", containerId)
                        .redirectErrorStream(true)
                        .start();
                inspect.getInputStream().transferTo(OutputStream.nullOutputStream());
                if (inspect.waitFor(5, TimeUnit.SECONDS) && inspect.exitValue() != 0) {
                    return;
                }
            } catch (IOException exception) {
                return;
            }
            Thread.sleep(50L);
        }
    }

    /**
     * Scans {@code docker ps -a --filter label=skillhub.eval.managed=true} using a quote-free Go
     * template (compatible with both POSIX {@code execve} and Windows {@code CreateProcess}) and
     * removes any container whose {@code skillhub.eval.taskId} label no longer corresponds to an
     * active evaluation task.
     */
    public static int sweepOrphanManagedContainers(String dockerBinary,
                                                   Predicate<Long> isTaskActivePredicate) {
        String bin = (dockerBinary == null || dockerBinary.isBlank()) ? "docker" : dockerBinary.trim();
        int maxOutputBytes = 512 * 1024;
        String output;
        try {
            Process proc = new ProcessBuilder(
                    bin,
                    "ps",
                    "-a",
                    "--filter", "label=skillhub.eval.managed=true",
                    "--format", "{{.ID}}|{{.Labels}}"
            ).redirectErrorStream(true).start();
            byte[] bytes;
            try (InputStream stream = proc.getInputStream()) {
                bytes = stream.readNBytes(maxOutputBytes + 1);
            }
            if (!proc.waitFor(15, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                return 0;
            }
            if (proc.exitValue() != 0) {
                return 0;
            }
            if (bytes.length > maxOutputBytes) {
                int lastNewline = maxOutputBytes - 1;
                while (lastNewline >= 0 && bytes[lastNewline] != '\n') {
                    lastNewline--;
                }
                if (lastNewline <= 0) {
                    return 0;
                }
                output = new String(bytes, 0, lastNewline, StandardCharsets.UTF_8);
            } else {
                output = new String(bytes, StandardCharsets.UTF_8);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return 0;
        } catch (IOException | RuntimeException exception) {
            log.debug("Skipped Docker orphan container sweep: {}", exception.getMessage());
            return 0;
        }

        int removed = 0;
        for (String rawLine : output.split("\\R")) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String[] cols = trimmed.split("\\|", 2);
            String containerId = cols[0].trim();
            if (!isManagedDockerIdentifier(containerId)) {
                continue;
            }
            Long taskId = cols.length > 1 ? extractManagedTaskIdFromLabels(cols[1]) : null;
            if (taskId != null && isTaskActivePredicate != null && isTaskActivePredicate.test(taskId)) {
                continue;
            }
            if (forceRemoveContainer(bin, containerId)) {
                removed++;
            }
        }
        return removed;
    }

    static Long extractManagedTaskIdFromLabels(String rawLabels) {
        if (rawLabels == null || rawLabels.isBlank()) {
            return null;
        }
        for (String entry : rawLabels.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.startsWith("skillhub.eval.taskId=")) {
                String val = trimmed.substring("skillhub.eval.taskId=".length()).trim();
                try {
                    return Long.valueOf(val);
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    @Override
    @PreDestroy
    public void close() {
        for (DockerRunState state : states.values()) {
            Process proc = state.startProcess.get();
            if (proc != null) {
                proc.destroyForcibly();
            }
            forceRemoveContainer(state.containerId);
            stageExtractor.cleanupStageDirectory(state.stageRootDir);
        }
        runnerWorkers.shutdownNow();
    }

    // ---------------------------------------------------------------- container execution lifecycle

    private String createIsolatedContainer(Long taskId,
                                           Path stagedInputDir,
                                           EvalProperties.DockerProperties dockerProps) {
        String containerName = "skillhub-eval-" + taskId + "-" + UUID.randomUUID().toString().substring(0, 8);
        String mountSpec = stagedInputDir.toAbsolutePath().normalize() + ":/eval-input:ro";

        String memoryLimit = sanitizeSizeToken(dockerProps.getMemoryLimit(), "512m");
        String tmpfsSize = sanitizeSizeToken(dockerProps.getTmpfsSize(), "128m");
        String workspaceTmpfsSize = sanitizeSizeToken(dockerProps.getWorkspaceTmpfsSize(), "64m");
        String cpuLimit = sanitizeCpuToken(dockerProps.getCpuLimit(), "1.0");

        List<String> cmd = List.of(
                dockerProps.getBinary(),
                "create",
                "-i",
                "--init",
                "--name", containerName,
                "--label", "skillhub.eval.managed=true",
                "--label", "skillhub.eval.taskId=" + taskId,
                "--network", "none",
                "--read-only",
                "--cap-drop", "ALL",
                "--security-opt", "no-new-privileges",
                "--pids-limit", String.valueOf(Math.max(16, dockerProps.getPidsLimit())),
                "--cpus", cpuLimit,
                "--memory", memoryLimit,
                "--memory-swap", memoryLimit,
                "--user", "10001:10001",
                "--tmpfs", "/tmp:rw,nosuid,nodev,size=" + tmpfsSize + ",uid=10001,gid=10001,mode=0700",
                "--tmpfs", "/workspace:rw,nosuid,nodev,size=" + workspaceTmpfsSize + ",uid=10001,gid=10001,mode=0700",
                "-v", mountSpec,
                "-e", "HOME=/tmp/runner-home",
                "-e", "XDG_CONFIG_HOME=/tmp/runner-home/.config",
                "-e", "XDG_DATA_HOME=/tmp/runner-home/.local/share",
                "-e", "XDG_CACHE_HOME=/tmp/runner-home/.cache",
                "-e", "XDG_STATE_HOME=/tmp/runner-home/.local/state",
                "-e", "OPENCODE_DISABLE_AUTOUPDATE=true",
                "-e", "OPENCODE_DISABLE_MODELS_FETCH=true",
                dockerProps.getImage()
        );

        try {
            Process proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            byte[] outBytes;
            try (InputStream stream = proc.getInputStream()) {
                outBytes = stream.readNBytes(16_384);
            }
            boolean exited = proc.waitFor(25, TimeUnit.SECONDS);
            if (!exited) {
                proc.destroyForcibly();
                throw new DomainBadRequestException("error.eval.runner.dockerUnavailable");
            }
            String output = new String(outBytes, StandardCharsets.UTF_8).trim();
            if (proc.exitValue() != 0 || output.isBlank()) {
                log.warn("docker create failed for eval task {} (exit={}): {}",
                        taskId, proc.exitValue(), truncateLine(output, 300));
                throw new DomainBadRequestException("error.eval.runner.dockerUnavailable");
            }
            String[] lines = output.split("\\R");
            return lines[lines.length - 1].trim();
        } catch (DomainBadRequestException exception) {
            throw exception;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new DomainBadRequestException("error.eval.runner.dockerUnavailable");
        } catch (IOException exception) {
            log.warn("Docker binary unavailable while creating container for eval task {}: {}",
                    taskId, exception.getMessage());
            throw new DomainBadRequestException("error.eval.runner.dockerUnavailable");
        }
    }

    @SuppressWarnings("unchecked")
    private void runContainerLifecycle(Long taskId,
                                       String containerId,
                                       String skillSlug,
                                       String snapshotUri,
                                       DockerRunState state) {
        String logKey = "eval/tasks/" + taskId + "/run.log";
        Process proc = null;
        Thread stderrDrainer = null;
        EvalTaskStatus settledStatus = EvalTaskStatus.FAILED;
        try {
            if (state.cancelled.get()) {
                settledStatus = EvalTaskStatus.CANCELLED;
                return;
            }

            EvalDatasetSpec datasetSpec = loadFrozenDatasetSpec(snapshotUri);
            String dockerBin = evalProperties.getDocker().getBinary();
            proc = new ProcessBuilder(dockerBin, "start", "-a", "-i", containerId).start();
            state.startProcess.set(proc);

            if (state.cancelled.get()) {
                proc.destroyForcibly();
                settledStatus = EvalTaskStatus.CANCELLED;
                return;
            }

            InputStream stderrStream = new BufferedInputStream(proc.getErrorStream(), 16_384);
            stderrDrainer = new Thread(() -> drainStderr(stderrStream, state),
                    "docker-eval-stderr-" + taskId);
            stderrDrainer.setDaemon(true);
            stderrDrainer.start();

            Map<String, String> outputsByCase = new LinkedHashMap<>();
            List<Map<String, Object>> trajectoryEvents = new ArrayList<>();
            int maxLlmCalls = Math.max(1, evalProperties.getDocker().getMaxLlmCallsPerTask());
            int llmCallsUsed = 0;
            boolean completeFrameSeen = false;

            OutputStream containerStdin = proc.getOutputStream();
            InputStream containerStdout = new BufferedInputStream(proc.getInputStream(), 16_384);

            String line;
            while ((line = readBoundedUtf8Line(containerStdout, MAX_FRAME_LINE_BYTES)) != null) {
                if (state.cancelled.get() || Thread.currentThread().isInterrupted()) {
                    settledStatus = EvalTaskStatus.CANCELLED;
                    return;
                }
                if (!line.startsWith(FRAME_PREFIX)) {
                    if (!line.isBlank()) {
                        state.appendLogLine("[container] " + truncateLine(line, 500));
                    }
                    continue;
                }

                Map<String, Object> frame = objectMapper.readValue(
                        line.substring(FRAME_PREFIX.length()), MAP_TYPE);
                String type = String.valueOf(frame.get("type"));

                switch (type) {
                    case "log" -> {
                        state.appendLogLine(String.valueOf(frame.getOrDefault("line", "")));
                        maybeFlushIncrementalLog(logKey, state, 0);
                    }
                    case "llm_request" -> {
                        if (simulatedStepDelayMs > 0L) {
                            Thread.sleep(simulatedStepDelayMs);
                        }
                        String reqId = String.valueOf(frame.get("id"));
                        String caseId = frame.get("caseId") == null ? null : String.valueOf(frame.get("caseId"));
                        llmCallsUsed++;
                        GatewayReply reply;
                        if (llmCallsUsed > maxLlmCalls) {
                            reply = GatewayReply.error(429,
                                    "Per-task LLM request ceiling (" + maxLlmCalls + ") exceeded");
                        } else {
                            Map<String, Object> reqBody = frame.get("body") instanceof Map<?, ?> m
                                    ? (Map<String, Object>) m
                                    : Map.of();
                            reply = agentLlmGateway.completeChat(
                                    taskId, skillSlug, caseId, datasetSpec, reqBody);
                        }
                        writeFrameToContainer(containerStdin, buildLlmResponseFrame(reqId, reply));
                    }
                    case "case_result" -> {
                        String caseId = String.valueOf(frame.get("caseId"));
                        String output = frame.get("output") == null ? "" : String.valueOf(frame.get("output"));
                        outputsByCase.put(caseId, output);
                        if (frame.get("events") instanceof List<?> rawEvents) {
                            for (Object evt : rawEvents) {
                                if (evt instanceof Map<?, ?> evtMap && trajectoryEvents.size() < 2_048) {
                                    trajectoryEvents.add((Map<String, Object>) evtMap);
                                }
                            }
                        }
                        maybeFlushIncrementalLog(logKey, state, outputsByCase.size());
                    }
                    case "complete" -> {
                        completeFrameSeen = true;
                        try {
                            containerStdin.close();
                        } catch (IOException ignored) {
                            // closing stdin signals EOF so container reader exits cleanly
                        }
                    }
                    default -> log.debug("Ignored unknown eval harness frame '{}' for task {}", type, taskId);
                }
            }

            int exitCode = proc.waitFor();
            if (stderrDrainer != null) {
                stderrDrainer.join(2_000L);
            }

            if (state.cancelled.get()) {
                settledStatus = EvalTaskStatus.CANCELLED;
                return;
            }
            if (exitCode != 0 || !completeFrameSeen) {
                state.appendLogLine("[docker-runner] container exited abnormally (exitCode="
                        + exitCode + ", completeFrame=" + completeFrameSeen + ")");
                settledStatus = EvalTaskStatus.FAILED;
                return;
            }

            String trajectoryKey = "eval/tasks/" + taskId + "/trajectory.json";
            byte[] trajectoryBytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(Map.of(
                    "taskId", taskId,
                    "runtime", RUNTIME_TYPE,
                    "containerId", shortContainerId(containerId),
                    "model", evalProperties.getLlm().getModel(),
                    "llmCallsUsed", llmCallsUsed,
                    "events", trajectoryEvents
            ));
            objectStorageService.putObject(
                    trajectoryKey,
                    new ByteArrayInputStream(trajectoryBytes),
                    trajectoryBytes.length,
                    "application/json"
            );

            state.appendLogLine("[docker-runner] completed cases=" + outputsByCase.size()
                    + " llmCalls=" + llmCallsUsed);
            flushLogToStorage(logKey, state);

            EvaluationSummary summary = ruleEvaluator.evaluateAll(datasetSpec, outputsByCase);
            state.report = EvalReport.create(
                    taskId,
                    summary.caseResults(),
                    summary.overallScore(),
                    logKey,
                    trajectoryKey,
                    Instant.now(clock)
            );
            settledStatus = EvalTaskStatus.SUCCEEDED;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            settledStatus = state.cancelled.get() ? EvalTaskStatus.CANCELLED : EvalTaskStatus.FAILED;
            state.appendLogLine("[docker-runner] worker interrupted");
        } catch (IOException | RuntimeException exception) {
            settledStatus = state.cancelled.get() ? EvalTaskStatus.CANCELLED : EvalTaskStatus.FAILED;
            state.appendLogLine("[docker-runner] execution failed: " + exception.getClass().getSimpleName());
            if (!state.cancelled.get()) {
                log.warn("Docker evaluation task {} failed: {}", taskId, exception.getMessage());
            }
        } finally {
            try {
                if (proc != null && proc.isAlive()) {
                    proc.destroyForcibly();
                }
                forceRemoveContainer(containerId);
                stageExtractor.cleanupStageDirectory(state.stageRootDir);
                flushLogToStorage(logKey, state);
            } catch (RuntimeException cleanupException) {
                log.warn("Unexpected cleanup error for eval task {}: {}",
                        taskId, cleanupException.getClass().getSimpleName());
            } finally {
                if (!state.status.isTerminal()) {
                    if (settledStatus == EvalTaskStatus.SUCCEEDED || state.report != null) {
                        state.status = EvalTaskStatus.SUCCEEDED;
                    } else {
                        state.status = state.cancelled.get() ? EvalTaskStatus.CANCELLED : settledStatus;
                    }
                }
                recordTerminalForEviction(taskId);
            }
        }
    }

    private void writeFrameToContainer(OutputStream stdin, Map<String, Object> payload) throws IOException {
        byte[] encoded = (FRAME_PREFIX + objectMapper.writeValueAsString(payload) + "\n")
                .getBytes(StandardCharsets.UTF_8);
        synchronized (stdin) {
            stdin.write(encoded);
            stdin.flush();
        }
    }

    private static Map<String, Object> buildLlmResponseFrame(String reqId, GatewayReply reply) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("type", "llm_response");
        frame.put("id", reqId);
        frame.put("status", reply.status());
        if (reply.body() != null) {
            frame.put("body", reply.body());
        }
        if (reply.error() != null) {
            frame.put("error", reply.error());
        }
        return frame;
    }

    private static void drainStderr(InputStream stderr, DockerRunState state) {
        try {
            String line;
            while ((line = readBoundedUtf8Line(stderr, 16_384)) != null) {
                if (!line.isBlank()) {
                    state.appendLogLine("[stderr] " + truncateLine(line, 500));
                }
            }
        } catch (IOException ignored) {
            // stream closed on container exit
        }
    }

    static String readBoundedUtf8Line(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(256);
        int b;
        boolean sawAny = false;
        while ((b = in.read()) != -1) {
            sawAny = true;
            if (b == '\n') {
                break;
            }
            if (b == '\r') {
                continue;
            }
            if (buf.size() < maxBytes) {
                buf.write(b);
            } else {
                throw new IOException("Container protocol frame exceeded " + maxBytes + " byte ceiling");
            }
        }
        if (!sawAny && buf.size() == 0) {
            return null;
        }
        return buf.toString(StandardCharsets.UTF_8);
    }

    private EvalDatasetSpec loadFrozenDatasetSpec(String snapshotUri) throws IOException {
        int maxBytes = evalProperties.getMaxDatasetBytes() > 0
                ? evalProperties.getMaxDatasetBytes()
                : EvalDatasetValidator.DEFAULT_MAX_DATASET_BYTES;
        try (InputStream stream = objectStorageService.getObject(snapshotUri)) {
            byte[] bytes = stream.readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) {
                throw new IllegalStateException("Frozen dataset snapshot exceeds configured byte budget");
            }
            return datasetValidator.parseAndValidate(new String(bytes, StandardCharsets.UTF_8), maxBytes);
        }
    }

    private void maybeFlushIncrementalLog(String logKey, DockerRunState state, int completedCases) {
        boolean hitCaseStride = completedCases > 0
                && (completedCases % INCREMENTAL_LOG_FLUSH_CASE_STRIDE == 0);
        boolean hitTimeInterval = (System.nanoTime() - state.lastFlushNanos) >= INCREMENTAL_LOG_FLUSH_INTERVAL_NANOS;
        if (hitCaseStride || hitTimeInterval) {
            flushLogToStorage(logKey, state);
        }
    }

    private void flushLogToStorage(String logKey, DockerRunState state) {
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
                state.lastFlushNanos = System.nanoTime();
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
            DockerRunState candidate = states.get(oldest);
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

    static String sanitizeCpuToken(String raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String trimmed = raw.trim();
        return trimmed.matches("^(?:0\\.[0-9]*[1-9][0-9]*|[1-9][0-9]*(?:\\.[0-9]+)?)$")
                ? trimmed
                : fallback;
    }

    private static String sanitizeSizeToken(String raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String trimmed = raw.trim();
        return trimmed.matches("^[1-9][0-9]*[kmgKMG]?$") ? trimmed : fallback;
    }

    private static String shortContainerId(String containerId) {
        if (containerId == null) {
            return "";
        }
        return containerId.length() <= 12 ? containerId : containerId.substring(0, 12);
    }

    private static String truncateLine(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, maxChars) + "...";
    }
}
