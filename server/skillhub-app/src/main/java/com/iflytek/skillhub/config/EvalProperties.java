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

    /** Default per-task execution timeout in seconds when omitted by the caller. */
    private int defaultTaskTimeoutSeconds = EvalTask.DEFAULT_TIMEOUT_SECONDS;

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

    public static class LlmProperties {

        private String mode = "disabled";

        private String baseUrl = "https://openrouter.ai/api/v1";

        private String apiKey = "";

        private String model = "deepseek/deepseek-v4.1-flash-1214";

        private int timeoutSeconds = 60;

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
