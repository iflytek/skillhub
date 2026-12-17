package com.iflytek.skillhub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.gateway.GatewayAssertionVerifier.Verified;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Purpose;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Ticket;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class GatewayBrowserTransactionStore {
    private static final String KEY = "skillhub:{gateway-browser}:";
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final SamlBrowserTransactionStore tokens;

    public GatewayBrowserTransactionStore(StringRedisTemplate redis, ObjectMapper mapper, SamlBrowserTransactionStore tokens) {
        this.redis = redis;
        this.mapper = mapper;
        this.tokens = tokens;
    }

    Ticket start(State state) {
        Ticket ticket = tokens.ticket();
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(requestKey(ticket.handle()),
                encode(ticket.binding(), state), Duration.ofMinutes(5)))) {
            throw denied();
        }
        return ticket;
    }

    State request(String state, String binding) {
        return read(requestKey(state), binding, State.class);
    }

    Ticket validated(String state, String binding, State request, String issuer, Verified verified, Instant now) {
        var ticket = tokens.ticket();
        var next = new Ticket("gateway_" + ticket.handle(), ticket.binding());
        var deadline = verified.expiresAt().isBefore(verified.keyExpiresAt()) ? verified.expiresAt() : verified.keyExpiresAt();
        var pending = new Pending(request, verified.subject(), now, deadline);
        // Issuer-wide jti uniqueness survives key rotation, multiple connections and different application nodes.
        var keys = List.of(requestKey(state), confirmationKey(next.handle()),
                KEY + "seen:" + SamlBrowserTransactionStore.hash(issuer + "\0" + verified.id()));
        if (!Long.valueOf(1).equals(redis.execute(BrowserLoginScripts.VALIDATE, keys, prefix(binding),
                encode(next.binding(), pending), Long.toString(Duration.ofMinutes(5).toMillis())))) {
            throw denied();
        }
        return next;
    }

    Pending confirmation(String attempt, String binding) {
        return read(confirmationKey(attempt), binding, Pending.class);
    }

    void consume(String attempt, String binding) {
        if (!Long.valueOf(1).equals(redis.execute(BrowserLoginScripts.CONSUME, List.of(confirmationKey(attempt)), prefix(binding)))) {
            throw denied();
        }
    }

    private <T> T read(String key, String binding, Class<T> type) {
        String proof = prefix(binding);
        String value = redis.opsForValue().get(key);
        if (value == null || !value.startsWith(proof)) {
            throw denied();
        }
        try {
            return mapper.readValue(value.substring(proof.length()), type);
        } catch (JsonProcessingException invalid) {
            throw denied();
        }
    }

    private String encode(String binding, Object data) {
        try {
            return prefix(binding) + mapper.writeValueAsString(data);
        } catch (JsonProcessingException invalid) {
            throw denied();
        }
    }

    private static String prefix(String binding) {
        return SamlBrowserTransactionStore.hash(token(binding)) + ":";
    }

    private static String requestKey(String state) { return KEY + "request:" + token(state); }
    private static String confirmationKey(String attempt) {
        if (attempt == null || !attempt.startsWith("gateway_")) {
            throw denied();
        }
        return KEY + "confirm:" + token(attempt.substring(8));
    }

    private static String token(String value) {
        if (value == null || !TOKEN.matcher(value).matches()) {
            throw denied();
        }
        return value;
    }

    static DomainBadRequestException denied() {
        return new DomainBadRequestException("error.auth.enterprise.gatewayUnavailable");
    }

    record State(Purpose purpose, String organizationId, String connectionId, String revisionId, String handle,
                 Instant revokedAt, String callback, String nonce, String returnTo, String sessionHash, String actorId,
                 SamlOriginalAccountProofService.Proof originalProof) {
        @Override public String toString() { return "State[" + purpose + "]"; }
    }
    record Pending(State state, String subject, Instant verifiedAt, Instant deadline) {
        @Override public String toString() { return "Pending[redacted]"; }
    }
}
