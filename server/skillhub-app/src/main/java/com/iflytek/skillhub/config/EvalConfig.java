package com.iflytek.skillhub.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.eval.EvalRunner;
import com.iflytek.skillhub.domain.eval.service.EvalDatasetValidator;
import com.iflytek.skillhub.domain.eval.service.EvalModelClient;
import com.iflytek.skillhub.domain.eval.service.EvalRuleEvaluator;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.service.eval.OpenAiCompatibleEvalModelClient;
import com.iflytek.skillhub.service.eval.RecordedEvalModelClient;
import com.iflytek.skillhub.service.eval.RecordedEvalRunner;
import com.iflytek.skillhub.storage.ObjectStorageService;
import java.time.Clock;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Wiring for the Agent Skill automated evaluation platform. Fails fast on unknown
 * {@code skillhub.eval.llm.mode} values and registers {@link RecordedEvalRunner} only
 * when explicitly enabled via {@code skillhub.eval.allow-recorded-runner=true}.
 */
@Configuration
@EnableConfigurationProperties(EvalProperties.class)
@ConditionalOnProperty(prefix = "skillhub.eval", name = "enabled", havingValue = "true", matchIfMissing = true)
public class EvalConfig {

    @Bean
    @ConditionalOnMissingBean(EvalModelClient.class)
    public EvalModelClient evalModelClient(EvalProperties properties, ObjectMapper objectMapper) {
        String rawMode = properties.getLlm().getMode();
        String mode = rawMode == null ? "" : rawMode.trim().toLowerCase(Locale.ROOT);
        return switch (mode) {
            case "disabled" -> prompt -> {
                throw new DomainBadRequestException("error.eval.llm.notConfigured");
            };
            case "recorded" -> new RecordedEvalModelClient(objectMapper);
            case "openai-compatible" -> new OpenAiCompatibleEvalModelClient(properties.getLlm(), objectMapper);
            default -> throw new IllegalStateException(
                    "Unsupported skillhub.eval.llm.mode: '" + rawMode
                            + "' (expected: disabled, openai-compatible, or recorded)");
        };
    }

    @Bean(name = "evalTaskTimer", destroyMethod = "shutdownNow")
    public ScheduledExecutorService evalTaskTimer() {
        java.util.concurrent.atomic.AtomicInteger counter = new java.util.concurrent.atomic.AtomicInteger(1);
        ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(2, runnable -> {
            Thread thread = new Thread(runnable, "eval-task-timeout-" + counter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
        timer.setRemoveOnCancelPolicy(true);
        return timer;
    }

    @Bean(name = "evalTaskExecutor")
    public Executor evalTaskExecutor(EvalProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        int threads = Math.max(1, properties.getExecutorThreads());
        executor.setCorePoolSize(threads);
        executor.setMaxPoolSize(threads);
        executor.setQueueCapacity(Math.max(1, properties.getExecutorQueueCapacity()));
        executor.setThreadNamePrefix("eval-task-worker-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.initialize();
        return executor;
    }

    @Bean
    @ConditionalOnProperty(prefix = "skillhub.eval", name = "allow-recorded-runner", havingValue = "true")
    public EvalRunner recordedEvalRunner(ObjectStorageService objectStorageService,
                                         EvalDatasetValidator datasetValidator,
                                         EvalRuleEvaluator ruleEvaluator,
                                         ObjectMapper objectMapper,
                                         Clock clock,
                                         EvalProperties properties) {
        return new RecordedEvalRunner(
                objectStorageService,
                datasetValidator,
                ruleEvaluator,
                objectMapper,
                clock,
                properties.getMaxDatasetBytes(),
                properties.getMaxLogReadBytes()
        );
    }
}
