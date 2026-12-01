package com.iflytek.skillhub.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.service.OrganizationOidcSelfLinkService.ActorProof;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/** Holds verified identity facts until the browser makes a one-time login decision. */
@Component
public class EnterpriseLoginConfirmationStore {
    public static final Duration LIFETIME = Duration.ofMinutes(5);
    private static final String KEY_PREFIX = "skillhub:enterprise:oidc:confirmation:";
    private static final String SELF_LINK_KEY_PREFIX = "skillhub:enterprise:oidc:self-link:confirmation:";
    private static final int TOKEN_LENGTH = 43;
    private static final DefaultRedisScript<String> CONSUME_SCRIPT = new DefaultRedisScript<>("""
            local value = redis.call('get', KEYS[1])
            if not value or string.sub(value, 1, string.len(ARGV[1])) ~= ARGV[1] then return nil end
            redis.call('del', KEYS[1])
            return string.sub(value, string.len(ARGV[1]) + 1)
            """, String.class);

    private final ObjectMapper mapper;
    private final StringRedisTemplate redis;
    private final SecureRandom random = new SecureRandom();

    public EnterpriseLoginConfirmationStore(ObjectMapper mapper, StringRedisTemplate redis) {
        this.mapper = mapper;
        this.redis = redis;
    }

    public Ticket save(PendingLogin pending) {
        // A distinct handle and namespace prevent older nodes from consuming self-link confirmations.
        String attempt = (pending.selfLink() == null ? "a" : "b") + token();
        String binding = token();
        try {
            redis.opsForValue().set(attemptKey(attempt), proofPrefix(binding) + mapper.writeValueAsString(pending),
                    LIFETIME);
            return new Ticket(attempt, binding);
        } catch (JsonProcessingException invalid) {
            throw unavailable();
        }
    }

    public PendingLogin read(String attempt, String binding) {
        requireBoundAttempt(attempt, binding);
        String proof = proofPrefix(binding);
        String value = redis.opsForValue().get(attemptKey(attempt));
        if (value == null || value.length() <= proof.length() || !MessageDigest.isEqual(
                proof.getBytes(StandardCharsets.US_ASCII),
                value.substring(0, proof.length()).getBytes(StandardCharsets.US_ASCII))) {
            throw unavailable();
        }
        return decode(attempt, value.substring(proof.length()));
    }

    public PendingLogin consume(String attempt, String binding) {
        requireBoundAttempt(attempt, binding);
        return decode(attempt, redis.execute(CONSUME_SCRIPT, List.of(attemptKey(attempt)), proofPrefix(binding)));
    }

    private PendingLogin decode(String attempt, String value) {
        if (value == null) {
            throw unavailable();
        }
        try {
            var pending = mapper.readValue(value, PendingLogin.class);
            if (isSelfLinkAttempt(attempt) != (pending.selfLink() != null)) {
                throw unavailable();
            }
            return pending;
        } catch (JsonProcessingException invalid) {
            throw unavailable();
        }
    }

    private String token() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static void requireBoundAttempt(String attempt, String binding) {
        if (attempt == null || !(attempt.startsWith("a") || isSelfLinkAttempt(attempt))
                || !opaqueToken(attempt.substring(1))
                || !opaqueToken(binding)) {
            throw unavailable();
        }
    }

    private static String attemptKey(String attempt) {
        return (isSelfLinkAttempt(attempt) ? SELF_LINK_KEY_PREFIX : KEY_PREFIX) + attempt;
    }

    private static boolean isSelfLinkAttempt(String attempt) {
        return attempt.startsWith("b");
    }

    private static boolean opaqueToken(String value) {
        return value != null && value.length() == TOKEN_LENGTH && value.matches("[A-Za-z0-9_-]+");
    }

    private static String proofPrefix(String binding) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(binding.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest) + "\n";
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    static DomainBadRequestException unavailable() {
        return new DomainBadRequestException("error.auth.enterprise.confirmationUnavailable");
    }

    public record Ticket(String attempt, String binding) {}

    public record PendingLogin(String publicHandle, String revisionId, String returnTo,
                               IdentityAssertion assertion, String accountName,
                               @JsonInclude(JsonInclude.Include.NON_NULL) ActorProof selfLink) {}
}
