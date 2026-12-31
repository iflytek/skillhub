package com.iflytek.skillhub.config;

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

    public LlmProperties getLlm() {
        return llm;
    }

    public static class LlmProperties {

        /**
         * Dataset generation client mode:
         * <ul>
         *   <li>{@code disabled} (default): rejects {@code /auto} with a clear configuration error
         *       instead of silently emitting synthetic test cases in production;</li>
         *   <li>{@code openai-compatible}: calls a live LLM endpoint (e.g. OpenRouter / DeepSeek);</li>
         *   <li>{@code recorded}: deterministic keyless replay for automated tests and CI.</li>
         * </ul>
         */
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
