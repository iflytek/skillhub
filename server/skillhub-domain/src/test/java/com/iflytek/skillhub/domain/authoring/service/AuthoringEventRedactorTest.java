package com.iflytek.skillhub.domain.authoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AuthoringEventRedactorTest {

    @Test
    void redactsSensitiveKeysRecursivelyWhilePreservingTokenMetrics() {
        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer top-secret-value");
        headers.put("X-Api-Key", "raw-key-12345");
        headers.put("Content-Type", "application/json");

        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("promptTokens", 120);
        usage.put("completionTokens", 45);
        usage.put("totalTokens", 165);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("headers", headers);
        payload.put("usage", usage);
        payload.put("client_secret", "super-secret");
        payload.put("optional_token", null);
        payload.put("nested", List.of(Map.of("password", "hunter2", "label", "ok")));

        Map<String, Object> sanitized = AuthoringEventRedactor.sanitizePayload(payload);

        assertThat(sanitized.get("client_secret")).isEqualTo(AuthoringEventRedactor.REDACTED);
        assertThat(sanitized.get("optional_token")).isNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> sanitizedHeaders = (Map<String, Object>) sanitized.get("headers");
        assertThat(sanitizedHeaders.get("Authorization")).isEqualTo(AuthoringEventRedactor.REDACTED);
        assertThat(sanitizedHeaders.get("X-Api-Key")).isEqualTo(AuthoringEventRedactor.REDACTED);
        assertThat(sanitizedHeaders.get("Content-Type")).isEqualTo("application/json");
        @SuppressWarnings("unchecked")
        Map<String, Object> sanitizedUsage = (Map<String, Object>) sanitized.get("usage");
        assertThat(sanitizedUsage).containsEntry("promptTokens", 120)
                .containsEntry("completionTokens", 45)
                .containsEntry("totalTokens", 165);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> nested = (List<Map<String, Object>>) sanitized.get("nested");
        assertThat(nested.get(0)).containsEntry("password", AuthoringEventRedactor.REDACTED)
                .containsEntry("label", "ok");
    }

    @Test
    void scrubsInlineCredentialsFromLogsAndUrls() {
        String raw = "Calling https://alice:s3cr3t@api.example.com/v1 with "
                + "Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig and key sk-proj-abcdefghijklmnop123456 "
                + "and OPENAI_API_KEY=my-plain-secret";

        String sanitized = AuthoringEventRedactor.sanitizeText(raw);

        assertThat(sanitized)
                .doesNotContain("s3cr3t")
                .doesNotContain("eyJhbGciOiJIUzI1NiJ9")
                .doesNotContain("sk-proj-abcdefghijklmnop123456")
                .doesNotContain("my-plain-secret")
                .contains("https://[REDACTED]@api.example.com/v1")
                .contains("Bearer [REDACTED]")
                .contains("OPENAI_API_KEY=[REDACTED]");
    }

    @Test
    void scrubsPemPrivateKeysAndGithubOrAwsTokens() {
        String raw = "-----BEGIN RSA PRIVATE KEY-----\nMIIEowIBAAKCAQEAt\n-----END RSA PRIVATE KEY-----\n"
                + "ghp_1234567890abcdefghij1234567890abcd AKIAIOSFODNN7EXAMPLE";

        String sanitized = AuthoringEventRedactor.sanitizeText(raw);

        assertThat(sanitized)
                .doesNotContain("MIIEowIBAAKCAQEAt")
                .doesNotContain("ghp_1234567890")
                .doesNotContain("AKIAIOSFODNN7EXAMPLE")
                .contains(AuthoringEventRedactor.REDACTED);
    }

    @Test
    void truncatesOversizedStringsWithoutDroppingPrefix() {
        String oversized = "a".repeat(AuthoringEventRedactor.MAX_STRING_LENGTH + 500);

        String sanitized = AuthoringEventRedactor.sanitizeText(oversized);

        assertThat(sanitized).endsWith("... [truncated]");
        assertThat(sanitized.length())
                .isEqualTo(AuthoringEventRedactor.MAX_STRING_LENGTH + "... [truncated]".length());
    }

    @Test
    void handlesNullInputsSafely() {
        assertThat(AuthoringEventRedactor.sanitizePayload(null)).isNull();
        assertThat(AuthoringEventRedactor.sanitizeText(null)).isNull();
    }
}
