package com.iflytek.skillhub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.regex.Pattern;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Short-lived, private proof of the directory candidate reviewed by an administrator. */
@Component
public class LdapRegistrationAttemptStore {
    private static final String KEY_PREFIX = "skillhub:enterprise:ldap:registration:";
    private static final Duration LIFETIME = Duration.ofMinutes(5);
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final ObjectMapper mapper;
    private final StringRedisTemplate redis;
    private final SecureRandom random = new SecureRandom();

    public LdapRegistrationAttemptStore(ObjectMapper mapper, StringRedisTemplate redis) {
        this.mapper = mapper;
        this.redis = redis;
    }

    String save(PendingRegistration pending) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String attempt = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        try {
            if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key(attempt), mapper.writeValueAsString(pending),
                    LIFETIME))) {
                throw unavailable();
            }
            return attempt;
        } catch (JsonProcessingException | DataAccessException failure) {
            throw unavailable();
        }
    }

    PendingRegistration read(String attempt, String organizationId, String connectionId, String actorId) {
        try {
            PendingRegistration pending = decode(redis.opsForValue().get(key(attempt)));
            if (!organizationId.equals(pending.organizationId()) || !connectionId.equals(pending.connectionId())
                    || !actorId.equals(pending.actorId())) {
                throw invalidAttempt();
            }
            return pending;
        } catch (DataAccessException failure) {
            throw unavailable();
        }
    }

    void consume(String attempt, PendingRegistration expected) {
        try {
            // Only called after read has checked the scope. A saved token is immutable and unique.
            if (!expected.equals(decode(redis.opsForValue().getAndDelete(key(attempt))))) {
                throw invalidAttempt();
            }
        } catch (DataAccessException failure) {
            throw unavailable();
        }
    }

    private PendingRegistration decode(String value) {
        if (value == null) {
            throw invalidAttempt();
        }
        try {
            PendingRegistration pending = mapper.readValue(value, PendingRegistration.class);
            if (pending == null) {
                throw invalidAttempt();
            }
            return pending;
        } catch (JsonProcessingException invalid) {
            throw invalidAttempt();
        }
    }

    private static String key(String attempt) {
        if (attempt == null || !TOKEN.matcher(attempt).matches()) {
            throw invalidAttempt();
        }
        return KEY_PREFIX + attempt;
    }

    static DomainBadRequestException invalidAttempt() {
        return new DomainBadRequestException("error.ldapRegistration.attemptUnavailable");
    }

    private static AuthFlowException unavailable() {
        return new AuthFlowException(HttpStatus.SERVICE_UNAVAILABLE, "error.ldapRegistration.unavailable");
    }

    record PendingRegistration(String organizationId, String connectionId, String actorId, String revisionId,
                               long secretVersion, String username, String subject, MembershipSelection membership) {
        @Override
        public String toString() {
            return "PendingRegistration";
        }
    }

    record MembershipSelection(String id, long version) {}
}
