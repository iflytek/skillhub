package com.iflytek.skillhub.config;

import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.domain.eval.service.EvalDatasetValidator;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for the Agent Skill Automated Evaluation Platform
 * ({@code skillhub.eval.*}).
 */
@ConfigurationProperties(prefix = "skillhub.eval")
public class EvalProperties {

    private boolean enabled = true;

    /** Shared UTF-8 byte ceiling for custom uploads, frozen dataset snapshots, and snapshot reads. */
    private int maxDatasetBytes = EvalDatasetValidator.DEFAULT_MAX_DATASET_BYTES;

    /** Maximum concurrent in-flight {@code /auto} LLM dataset generation requests per instance. */
    private int maxConcurrentAutoGenerations = 4;

    /** Worker threads dedicated to evaluation task execution. */
    private int executorThreads = 4;

    /** Bounded queue capacity for pending evaluation tasks before controlled rejection. */
    private int executorQueueCapacity = 64;

    /**
     * Default per-task execution timeout in seconds when omitted by the caller
     * (900s = 5 default cases × 180s per-case ceiling, leaving room for reasoning models).
     */
    private int defaultTaskTimeoutSeconds = 900;

    /** Hard ceiling on per-task execution timeout in seconds (default 30 minutes). */
    private int maxTaskTimeoutSeconds = 1_800;

    /** Maximum bytes returned in a single {@code readLog} slice (default 64 KiB). */
    private int maxLogReadBytes = 65_536;

    /** Poll interval in milliseconds while waiting for an asynchronous {@code EvalRunner} to settle. */
    private long runnerPollIntervalMs = 500L;

    /**
     * Default Agent runtime identifier used when a task request omits {@code runtimeType}.
     * Defaults to {@code "opencode"} (provided by the Docker sandbox runner); keyless offline
     * tests explicitly enable {@code allowRecordedRunner=true} and use {@code "recorded"}.
     */
    private String defaultRuntime = "opencode";

    /**
     * Registers {@code RecordedEvalRunner} ({@code runtimeType = "recorded"}) when {@code true}.
     * Defaults to {@code false} so production deployments never run synthetic evaluations.
     */
    private boolean allowRecordedRunner = false;

    private final LlmProperties llm = new LlmProperties();

    private final DockerProperties docker = new DockerProperties();

    private final RecoveryProperties recovery = new RecoveryProperties();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getMaxDatasetBytes() {
        return maxDatasetBytes;
    }

    public void setMaxDatasetBytes(int maxDatasetBytes) {
        this.maxDatasetBytes = maxDatasetBytes;
    }

    public int getMaxConcurrentAutoGenerations() {
        return maxConcurrentAutoGenerations;
    }

    public void setMaxConcurrentAutoGenerations(int maxConcurrentAutoGenerations) {
        this.maxConcurrentAutoGenerations = maxConcurrentAutoGenerations;
    }

    public int getExecutorThreads() {
        return executorThreads;
    }

    public void setExecutorThreads(int executorThreads) {
        this.executorThreads = executorThreads;
    }

    public int getExecutorQueueCapacity() {
        return executorQueueCapacity;
    }

    public void setExecutorQueueCapacity(int executorQueueCapacity) {
        this.executorQueueCapacity = executorQueueCapacity;
    }

    public int getDefaultTaskTimeoutSeconds() {
        return defaultTaskTimeoutSeconds;
    }

    public void setDefaultTaskTimeoutSeconds(int defaultTaskTimeoutSeconds) {
        this.defaultTaskTimeoutSeconds = defaultTaskTimeoutSeconds;
    }

    public int getMaxTaskTimeoutSeconds() {
        return maxTaskTimeoutSeconds;
    }

    public void setMaxTaskTimeoutSeconds(int maxTaskTimeoutSeconds) {
        this.maxTaskTimeoutSeconds = maxTaskTimeoutSeconds;
    }

    public int getMaxLogReadBytes() {
        return maxLogReadBytes;
    }

    public void setMaxLogReadBytes(int maxLogReadBytes) {
        this.maxLogReadBytes = maxLogReadBytes;
    }

    public long getRunnerPollIntervalMs() {
        return runnerPollIntervalMs;
    }

    public void setRunnerPollIntervalMs(long runnerPollIntervalMs) {
        this.runnerPollIntervalMs = runnerPollIntervalMs;
    }

    public String getDefaultRuntime() {
        return defaultRuntime;
    }

    public void setDefaultRuntime(String defaultRuntime) {
        this.defaultRuntime = defaultRuntime;
    }

    public boolean isAllowRecordedRunner() {
        return allowRecordedRunner;
    }

    public void setAllowRecordedRunner(boolean allowRecordedRunner) {
        this.allowRecordedRunner = allowRecordedRunner;
    }

    public LlmProperties getLlm() {
        return llm;
    }

    public DockerProperties getDocker() {
        return docker;
    }

    public RecoveryProperties getRecovery() {
        return recovery;
    }

    public static class RecoveryProperties {

        /** Runs non-terminal task reconciliation automatically on {@code ApplicationReadyEvent}. */
        private boolean startupEnabled = true;

        /**
         * Defaults to {@code false} so Kubernetes/Helm rolling restarts in multi-replica clusters
         * never interrupt fresh tasks executing on peer replicas (settling only tasks past
         * {@code createdAt + timeoutSeconds + graceSeconds}). Single-node deployments may opt into
         * {@code true} for immediate post-restart convergence of all unowned non-terminal tasks.
         */
        private boolean startupReconcileAllUnowned = false;

        /** Enables periodic background sweeping of expired tasks, orphan containers, and stage dirs. */
        private boolean scheduledEnabled = true;

        /** Fixed delay in milliseconds between background lifecycle sweeps (default 60s). */
        private long sweepIntervalMs = 60_000L;

        /** Grace buffer in seconds added onto a task's {@code timeoutSeconds} before forced sweep settlement. */
        private int graceSeconds = 60;

        /** Minimum age in seconds before an unreferenced task staging directory is deleted. */
        private int orphanStageMinAgeSeconds = 120;

        /** Maximum number of non-terminal tasks fetched per keyset-paginated recovery batch. */
        private int batchSize = 200;

        public boolean isStartupEnabled() {
            return startupEnabled;
        }

        public void setStartupEnabled(boolean startupEnabled) {
            this.startupEnabled = startupEnabled;
        }

        public boolean isStartupReconcileAllUnowned() {
            return startupReconcileAllUnowned;
        }

        public void setStartupReconcileAllUnowned(boolean startupReconcileAllUnowned) {
            this.startupReconcileAllUnowned = startupReconcileAllUnowned;
        }

        public boolean isScheduledEnabled() {
            return scheduledEnabled;
        }

        public void setScheduledEnabled(boolean scheduledEnabled) {
            this.scheduledEnabled = scheduledEnabled;
        }

        public long getSweepIntervalMs() {
            return sweepIntervalMs;
        }

        public void setSweepIntervalMs(long sweepIntervalMs) {
            this.sweepIntervalMs = sweepIntervalMs;
        }

        public int getGraceSeconds() {
            return graceSeconds;
        }

        public void setGraceSeconds(int graceSeconds) {
            this.graceSeconds = graceSeconds;
        }

        public int getOrphanStageMinAgeSeconds() {
            return orphanStageMinAgeSeconds;
        }

        public void setOrphanStageMinAgeSeconds(int orphanStageMinAgeSeconds) {
            this.orphanStageMinAgeSeconds = orphanStageMinAgeSeconds;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }
    }

    public static class DockerProperties {

        /**
         * Opt-in registration flag for {@code DockerOpenCodeEvalRunner} ({@code runtimeType = "opencode"}).
         * Defaults to {@code false} so deployments without a local Docker daemon or prebuilt
         * {@code skillhub-eval-runner} image reject tasks synchronously at validation time rather
         * than failing asynchronously after queueing.
         */
        private boolean enabled = false;

        private String binary = "docker";

        private String image = "skillhub-eval-runner:latest";

        private String cpuLimit = "1.0";

        private String memoryLimit = "512m";

        private int pidsLimit = 64;

        private String tmpfsSize = "128m";

        private String workspaceTmpfsSize = "64m";

        private int perCaseTimeoutSeconds = 180;

        private int maxLlmCallsPerTask = 64;

        private int maxSkillPackageBytes = 16 * 1024 * 1024;

        private int maxSkillFileCount = 256;

        private String stageRootDir = "";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getBinary() {
            return binary;
        }

        public void setBinary(String binary) {
            this.binary = binary;
        }

        public String getImage() {
            return image;
        }

        public void setImage(String image) {
            this.image = image;
        }

        public String getCpuLimit() {
            return cpuLimit;
        }

        public void setCpuLimit(String cpuLimit) {
            this.cpuLimit = cpuLimit;
        }

        public String getMemoryLimit() {
            return memoryLimit;
        }

        public void setMemoryLimit(String memoryLimit) {
            this.memoryLimit = memoryLimit;
        }

        public int getPidsLimit() {
            return pidsLimit;
        }

        public void setPidsLimit(int pidsLimit) {
            this.pidsLimit = pidsLimit;
        }

        public String getTmpfsSize() {
            return tmpfsSize;
        }

        public void setTmpfsSize(String tmpfsSize) {
            this.tmpfsSize = tmpfsSize;
        }

        public String getWorkspaceTmpfsSize() {
            return workspaceTmpfsSize;
        }

        public void setWorkspaceTmpfsSize(String workspaceTmpfsSize) {
            this.workspaceTmpfsSize = workspaceTmpfsSize;
        }

        public int getPerCaseTimeoutSeconds() {
            return perCaseTimeoutSeconds;
        }

        public void setPerCaseTimeoutSeconds(int perCaseTimeoutSeconds) {
            this.perCaseTimeoutSeconds = perCaseTimeoutSeconds;
        }

        public int getMaxLlmCallsPerTask() {
            return maxLlmCallsPerTask;
        }

        public void setMaxLlmCallsPerTask(int maxLlmCallsPerTask) {
            this.maxLlmCallsPerTask = maxLlmCallsPerTask;
        }

        public int getMaxSkillPackageBytes() {
            return maxSkillPackageBytes;
        }

        public void setMaxSkillPackageBytes(int maxSkillPackageBytes) {
            this.maxSkillPackageBytes = maxSkillPackageBytes;
        }

        public int getMaxSkillFileCount() {
            return maxSkillFileCount;
        }

        public void setMaxSkillFileCount(int maxSkillFileCount) {
            this.maxSkillFileCount = maxSkillFileCount;
        }

        public String getStageRootDir() {
            return stageRootDir;
        }

        public void setStageRootDir(String stageRootDir) {
            this.stageRootDir = stageRootDir;
        }
    }

    public static class LlmProperties {

        private String mode = "disabled";

        private String baseUrl = "https://openrouter.ai/api/v1";

        private String apiKey = "";

        private String model = "deepseek/deepseek-v4.1-flash-1214";

        /**
         * Default HTTP read/connect timeout per LLM completion call (180s so reasoning/thinking
         * models have ample headroom when generating multi-case auto datasets with stream=false).
         */
        private int timeoutSeconds = 180;

        private int defaultCaseCount = 5;

        /** Hard byte cap on raw HTTP responses from the upstream LLM endpoint (default 8 MiB). */
        private int maxResponseBytes = 8 * 1024 * 1024;

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public int getTimeoutSeconds() {
            return timeoutSeconds;
        }

        public void setTimeoutSeconds(int timeoutSeconds) {
            this.timeoutSeconds = timeoutSeconds;
        }

        public int getDefaultCaseCount() {
            return defaultCaseCount;
        }

        public void setDefaultCaseCount(int defaultCaseCount) {
            this.defaultCaseCount = defaultCaseCount;
        }

        public int getMaxResponseBytes() {
            return maxResponseBytes;
        }

        public void setMaxResponseBytes(int maxResponseBytes) {
            this.maxResponseBytes = maxResponseBytes;
        }
    }
}
