package com.iflytek.skillhub.search.postgres;

import com.openai.client.OpenAIClient;
import com.openai.client.OpenAIClientImpl;
import com.openai.core.ClientOptions;
import java.time.Duration;

/** Builds an OpenAI client whose transport never follows redirects and bounds response bodies. */
final class DiscoveryOpenAi {
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final long MAX_RESPONSE_BYTES = 4L * 1024 * 1024;

    static OpenAIClient client(String baseUrl, String apiKey, Duration timeout) {
        ClientOptions options = ClientOptions.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey.isBlank() ? "discovery-local" : apiKey)
                .timeout(timeout)
                .maxRetries(0)
                .httpClient(new DiscoveryHttpClient(CONNECT_TIMEOUT, timeout, MAX_RESPONSE_BYTES))
                .build();
        return new OpenAIClientImpl(options);
    }

    private DiscoveryOpenAi() {
    }
}
