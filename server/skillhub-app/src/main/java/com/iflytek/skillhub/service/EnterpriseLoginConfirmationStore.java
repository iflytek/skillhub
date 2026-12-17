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
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/** Holds browser-bound CAS transactions and verified identities pending explicit confirmation. */
@Component
public class EnterpriseLoginConfirmationStore {
    public static final Duration LIFETIME = Duration.ofMinutes(5);
    private static final String KEY_PREFIX = "skillhub:enterprise:oidc:confirmation:";
    private static final String SELF_LINK_KEY_PREFIX = "skillhub:enterprise:oidc:self-link:confirmation:";
    private static final String LDAP_CONFIRMATION_PREFIX = "skillhub:enterprise:ldap:confirmation:";
    private static final String CAS_TRANSACTION_PREFIX = "skillhub:enterprise:cas:tx:";
    private static final String CAS_CONFIRMATION_PREFIX = "skillhub:enterprise:cas:confirmation:";
    private static final String WORKPLACE_PREFIX = "skillhub:enterprise:workplace:tx:";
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
        return decode(attempt, readBoundValue(attemptKey(attempt), proof));
    }

    public PendingLogin consume(String attempt, String binding) {
        requireBoundAttempt(attempt, binding);
        return decode(attempt, redis.execute(CONSUME_SCRIPT, List.of(attemptKey(attempt)), proofPrefix(binding)));
    }

    Ticket saveWorkplace(WorkplaceLoginService.Transaction transaction) {
        var ticket = new Ticket(transaction.prefix() + token(), token());
        String key = WORKPLACE_PREFIX + digestToken(ticket.attempt());
        try {
            String value = proofPrefix(ticket.binding() + ":" + transaction.publicHandle())
                    + mapper.writeValueAsString(transaction);
            if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, value, LIFETIME))) throw unavailable();
            return ticket;
        } catch (JsonProcessingException | DataAccessException failure) {
            throw unavailable();
        }
    }

    WorkplaceLoginService.Transaction consumeWorkplace(String state, String binding, String publicHandle) {
        if (!WorkplaceLoginService.isState(state) || !opaqueToken(binding)) throw unavailable();
        try {
            String value = redis.execute(CONSUME_SCRIPT, List.of(WORKPLACE_PREFIX + digestToken(state)),
                    proofPrefix(binding + ":" + publicHandle));
            if (value == null) throw unavailable();
            var transaction = mapper.readValue(value, WorkplaceLoginService.Transaction.class);
            if (!state.startsWith(transaction.prefix()) || !transaction.publicHandle().equals(publicHandle)) throw unavailable();
            return transaction;
        } catch (JsonProcessingException | DataAccessException failure) {
            throw unavailable();
        }
    }

    String saveLdap(PendingLdap pending, String sessionId) {
        String attempt = "d" + token();
        try {
            if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(ldapKey(attempt, sessionId),
                    mapper.writeValueAsString(pending), LIFETIME))) throw unavailable();
            return attempt;
        } catch (JsonProcessingException | DataAccessException failure) {
            throw unavailable();
        }
    }

    PendingLdap ldap(String attempt, String sessionId, boolean consume) {
        String key = ldapKey(attempt, sessionId);
        try {
            String value = consume ? redis.opsForValue().getAndDelete(key) : redis.opsForValue().get(key);
            if (value == null) throw unavailable();
            return mapper.readValue(value, PendingLdap.class);
        } catch (JsonProcessingException | DataAccessException failure) {
            throw unavailable();
        }
    }

    public static boolean isLdapToken(String attempt) {
        return attempt != null && attempt.startsWith("d") && opaqueToken(attempt.substring(1));
    }

    private static String ldapKey(String attempt, String sessionId) {
        if (!isLdapToken(attempt) || sessionId == null || sessionId.isBlank()) throw unavailable();
        return LDAP_CONFIRMATION_PREFIX + digestToken(sessionId) + ":" + digestToken(attempt);
    }

    record PendingLdap(String publicHandle, String revisionId, long secretVersion, String registrationId,
                       long generation, String returnTo, IdentityAssertion assertion, String email) {
        @Override public String toString() { return "PendingLdap[redacted]"; }
    }

    Ticket newCasTicket(boolean linking) {
        return new Ticket((linking ? "l" : "c") + token(), token());
    }

    void saveCasTransaction(Ticket ticket, CasTransaction transaction) {
        saveCas(CAS_TRANSACTION_PREFIX, ticket, transaction);
    }

    CasTransaction readCasTransaction(String state, String binding) {
        var transaction = readCas(CAS_TRANSACTION_PREFIX, state, binding, CasTransaction.class);
        requireCasPurpose(state, transaction.selfLink());
        return transaction;
    }

    void consumeCasTransaction(String state, String binding) {
        casValue(CAS_TRANSACTION_PREFIX, state, binding, true);
    }

    Ticket saveCasConfirmation(PendingCas pending) {
        var ticket = newCasTicket(pending.selfLink() != null);
        saveCas(CAS_CONFIRMATION_PREFIX, ticket, pending);
        return ticket;
    }

    PendingCas readCasConfirmation(String attempt, String binding) {
        var pending = readCas(CAS_CONFIRMATION_PREFIX, attempt, binding, PendingCas.class);
        requireCasPurpose(attempt, pending.selfLink());
        return pending;
    }

    void consumeCasConfirmation(String attempt, String binding) {
        casValue(CAS_CONFIRMATION_PREFIX, attempt, binding, true);
    }

    PendingCas consumeCasLoginConfirmation(String attempt, String binding) {
        if (isCasSelfLink(attempt)) {
            throw unavailable();
        }
        // Keep storage errors retryable for a browser discarding an uncertain login attempt.
        String value = boundCasValue(CAS_CONFIRMATION_PREFIX, attempt, binding, true);
        try {
            var pending = mapper.readValue(value, PendingCas.class);
            requireCasPurpose(attempt, pending.selfLink());
            return pending;
        } catch (JsonProcessingException failure) {
            throw unavailable();
        }
    }

    public static boolean isCasToken(String value) {
        return value != null && value.length() == TOKEN_LENGTH + 1
                && (value.startsWith("c") || isCasSelfLink(value)) && opaqueToken(value.substring(1));
    }

    public static boolean isCasSelfLink(String value) {
        return value != null && value.startsWith("l");
    }

    private static void requireCasPurpose(String token, CasLinkProof proof) {
        if (isCasSelfLink(token) != (proof != null)) {
            throw unavailable();
        }
    }

    private void saveCas(String prefix, Ticket ticket, Object pending) {
        try {
            if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(casKey(prefix, ticket.attempt()),
                    proofPrefix(ticket.binding()) + mapper.writeValueAsString(pending), LIFETIME))) {
                throw unavailable();
            }
        } catch (JsonProcessingException | DataAccessException failure) {
            throw unavailable();
        }
    }

    private <T> T readCas(String prefix, String token, String binding, Class<T> type) {
        try {
            return mapper.readValue(casValue(prefix, token, binding, false), type);
        } catch (JsonProcessingException failure) {
            throw unavailable();
        }
    }

    private String casValue(String prefix, String token, String binding, boolean consume) {
        try {
            return boundCasValue(prefix, token, binding, consume);
        } catch (DataAccessException failure) {
            throw unavailable();
        }
    }

    private String boundCasValue(String prefix, String token, String binding, boolean consume) {
        if (!isCasToken(token) || !opaqueToken(binding)) {
            throw unavailable();
        }
        String key = casKey(prefix, token);
        String proof = proofPrefix(binding);
        String value = consume ? redis.execute(CONSUME_SCRIPT, List.of(key), proof) : readBoundValue(key, proof);
        if (value == null) {
            throw unavailable();
        }
        return value;
    }

    private String readBoundValue(String key, String proof) {
        String value = redis.opsForValue().get(key);
        if (value == null || value.length() <= proof.length() || !MessageDigest.isEqual(
                proof.getBytes(StandardCharsets.US_ASCII),
                value.substring(0, proof.length()).getBytes(StandardCharsets.US_ASCII))) {
            throw unavailable();
        }
        return value.substring(proof.length());
    }

    private static String casKey(String prefix, String token) {
        return prefix + digestToken(token);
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
        return digestToken(binding) + "\n";
    }

    private static String digestToken(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    static DomainBadRequestException unavailable() {
        return new DomainBadRequestException("error.auth.enterprise.confirmationUnavailable");
    }

    public record Ticket(String attempt, String binding) {
        @Override
        public String toString() {
            return "Ticket[redacted]";
        }
    }

    public record PendingLogin(String publicHandle, String revisionId, String returnTo,
                               IdentityAssertion assertion, String accountName,
                               @JsonInclude(JsonInclude.Include.NON_NULL) ActorProof selfLink,
                               @JsonInclude(JsonInclude.Include.NON_NULL) WorkplaceEvidence workplace) {
        public PendingLogin(String publicHandle, String revisionId, String returnTo,
                            IdentityAssertion assertion, String accountName, ActorProof selfLink) {
            this(publicHandle, revisionId, returnTo, assertion, accountName, selfLink, null);
        }

        @Override public String toString() { return "PendingLogin[redacted]"; }
    }

    public record WorkplaceEvidence(Instant revokedAt, SamlOriginalAccountProofService.Proof proof) {}

    record CasScope(String organizationId, String connectionId, String revisionId, String publicHandle,
                    String callbackUri, Instant revokedAt) {}

    record CasLinkProof(ActorProof actor, long organizationAuthorityVersion) {}

    record CasTransaction(CasScope scope, String service, String returnTo, CasLinkProof selfLink) {
        @Override
        public String toString() {
            return "CasTransaction[redacted]";
        }
    }

    record PendingCas(CasScope scope, String returnTo, IdentityAssertion assertion, String accountName,
                      String assertedEmail, CasLinkProof selfLink) {
        @Override
        public String toString() {
            return "PendingCas[redacted]";
        }
    }
}
