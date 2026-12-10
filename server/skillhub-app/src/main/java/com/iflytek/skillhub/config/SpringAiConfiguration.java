package com.iflytek.skillhub.config;

import java.time.Duration;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.Assert;

/** Enables a server-side chat client only on installations that opt in. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "skillhub.ai.enabled", havingValue = "true")
public class SpringAiConfiguration {

    @Bean
    OpenAiChatModel skillHubChatModel(@Value("${skillhub.ai.base-url}") String baseUrl,
                                      @Value("${skillhub.ai.api-key:}") String apiKey,
                                      @Value("${skillhub.ai.model}") String model,
                                      @Value("${skillhub.ai.timeout:30s}") Duration timeout) {
        Assert.hasText(baseUrl, "skillhub.ai.base-url is required");
        Assert.hasText(model, "skillhub.ai.model is required");
        Assert.isTrue(timeout.isPositive(), "skillhub.ai.timeout must be positive");
        return OpenAiChatModel.builder()
                .options(OpenAiChatOptions.builder().baseUrl(baseUrl).apiKey(apiKey).model(model)
                        .timeout(timeout).maxRetries(0).build())
                .build();
    }
}
