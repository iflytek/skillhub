package com.iflytek.skillhub.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.eval.service.EvalModelClient;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.service.eval.OpenAiCompatibleEvalModelClient;
import com.iflytek.skillhub.service.eval.RecordedEvalModelClient;
import java.util.Locale;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wiring for the Agent Skill automated evaluation platform. Fails fast on unknown
 * {@code skillhub.eval.llm.mode} values so production deployments never silently
 * fall back to synthetic recorded fixtures.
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
}
