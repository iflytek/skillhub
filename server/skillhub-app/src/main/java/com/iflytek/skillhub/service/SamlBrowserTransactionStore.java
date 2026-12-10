package com.iflytek.skillhub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.saml.SamlProtocolClient.Identity;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/** Redis owns the lifetime and both one-time transitions, including when different nodes handle each request. */
@Component
public class SamlBrowserTransactionStore {
    static final Duration LIFETIME = Duration.ofMinutes(5);
    private static final Duration REPLAY_WINDOW = Duration.ofMinutes(10);
    // The replay markers and both browser phases must share a Redis Cluster hash slot.
    private static final String KEY = "skillhub:{saml-browser}:";
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final DefaultRedisScript<Long> VALIDATE = new DefaultRedisScript<>("""
            local t = redis.call('GET', KEYS[1])
            local ttl = redis.call('PTTL', KEYS[1])
            if not t or ttl <= 0 or string.sub(t, 1, #ARGV[1]) ~= ARGV[1] then return 0 end
            for i = 2, #KEYS do
                if redis.call('EXISTS', KEYS[i]) ~= 0 then return 0 end
            end
            redis.call('SET', KEYS[2], ARGV[2], 'PX', ttl)
            for i = 3, #KEYS do redis.call('SET', KEYS[i], '1', 'PX', ARGV[3]) end
            redis.call('DEL', KEYS[1])
            return 1
            """, Long.class);
    private static final DefaultRedisScript<Long> CONSUME = new DefaultRedisScript<>("""
            local c = redis.call('GET', KEYS[1])
            if not c or string.sub(c, 1, #ARGV[1]) ~= ARGV[1] then return 0 end
            return redis.call('DEL', KEYS[1])
            """, Long.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final SecureRandom random = new SecureRandom();

    public SamlBrowserTransactionStore(StringRedisTemplate redis, ObjectMapper mapper) {
        this.redis = redis;
        this.mapper = mapper;
    }

    Ticket ticket() {
        return new Ticket(token(), token());
    }

    void start(Ticket ticket, Transaction transaction) {
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(transactionKey(ticket.handle()),
                encode(ticket.binding(), transaction), LIFETIME))) {
            throw unavailable();
        }
    }

    Transaction transaction(String relay, String binding) {
        return read(transactionKey(relay), binding, Transaction.class);
    }

    Ticket validated(String relay, String binding, Transaction state, Identity identity, Instant verifiedAt) {
        Ticket next = new Ticket("saml_" + token(), token());
        var keys = new ArrayList<String>(4);
        keys.add(transactionKey(relay));
        keys.add(confirmationKey(next.handle()));
        keys.add(replayKey(state, identity.issuer(), identity.assertionId()));
        if (identity.responseId() != null) {
            keys.add(replayKey(state, identity.issuer(), identity.responseId()));
        }
        Long accepted = redis.execute(VALIDATE, keys, prefix(binding),
                encode(next.binding(), new Pending(state, identity.subject(), identity.email(), verifiedAt)),
                Long.toString(REPLAY_WINDOW.toMillis()));
        if (!Long.valueOf(1).equals(accepted)) {
            throw unavailable();
        }
        return next;
    }

    Pending confirmation(String attempt, String binding) {
        return read(confirmationKey(attempt), binding, Pending.class);
    }

    void consume(String attempt, String binding) {
        if (!Long.valueOf(1).equals(redis.execute(CONSUME, List.of(confirmationKey(attempt)), prefix(binding)))) {
            throw unavailable();
        }
    }

    private <T> T read(String key, String binding, Class<T> type) {
        String proof = prefix(binding);
        String value = redis.opsForValue().get(key);
        if (value == null || !value.startsWith(proof)) {
            throw unavailable();
        }
        try {
            return mapper.readValue(value.substring(proof.length()), type);
        } catch (JsonProcessingException invalid) {
            throw unavailable();
        }
    }

    private String encode(String binding, Object data) {
        try {
            return prefix(binding) + mapper.writeValueAsString(data);
        } catch (JsonProcessingException invalid) {
            throw unavailable();
        }
    }

    private String token() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String hash(String value) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String prefix(String binding) {
        requireToken(binding);
        return hash(binding) + ":";
    }

    private static String transactionKey(String relay) {
        requireToken(relay);
        return KEY + "request:" + relay;
    }

    private static String confirmationKey(String attempt) {
        if (attempt == null || !attempt.startsWith("saml_")) {
            throw unavailable();
        }
        requireToken(attempt.substring(5));
        return KEY + "confirm:" + attempt;
    }

    private static String replayKey(Transaction state, String issuer, String id) {
        return KEY + "seen:" + hash(String.join("\0", state.organizationId(), state.connectionId(), issuer, id));
    }

    private static void requireToken(String value) {
        if (value == null || !TOKEN.matcher(value).matches()) {
            throw unavailable();
        }
    }

    static DomainBadRequestException unavailable() {
        return new DomainBadRequestException("error.auth.enterprise.samlUnavailable");
    }

    public enum Purpose { LOGIN, SELF_LINK, TRIAL }
    public record Ticket(String handle, String binding) {
        @Override public String toString() { return "Ticket[redacted]"; }
    }
    record Transaction(Purpose purpose, String organizationId, String connectionId, String revisionId,
                       String publicHandle, Instant revokedAt, String acsUrl, String spEntityId, String trustDigest, String requestId,
                       String returnTo, String sessionHash, String actorId, SamlOriginalAccountProofService.Proof originalProof) {
        @Override public String toString() { return "Transaction[" + purpose + "]"; }
    }
    record Pending(Transaction transaction, String subject, String email, Instant verifiedAt) {
        @Override public String toString() { return "Pending[redacted]"; }
    }
}
