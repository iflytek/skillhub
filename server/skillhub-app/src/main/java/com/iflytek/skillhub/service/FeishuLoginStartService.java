package com.iflytek.skillhub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.feishu.FeishuConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.feishu.FeishuProtocolClient;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/** Starts and consumes the browser transaction for one Feishu organization login. */
@Service
public class FeishuLoginStartService {
    private static final Duration LIFETIME = Duration.ofMinutes(5);
    private static final String KEY_PREFIX = "skillhub:enterprise:feishu:transaction:";
    private static final String TRIAL_KEY_PREFIX = "skillhub:enterprise:feishu:trial:";
    private static final String SELF_LINK_KEY_PREFIX = "skillhub:enterprise:feishu:self-link:";
    private static final DefaultRedisScript<String> CONSUME_SCRIPT = new DefaultRedisScript<>("""
            local value = redis.call('GET', KEYS[1])
            if not value then return nil end
            local newline = string.find(value, '\\n', 1, true)
            if not newline then return nil end
            local owner = string.sub(value, 1, newline - 1)
            if owner ~= ARGV[1] then return '__BINDING_MISMATCH__' end
            redis.call('DEL', KEYS[1])
            return string.sub(value, newline + 1)
            """, String.class);

    private final LoginConnectionRepository connections;
    private final LoginConnectionRevisionRepository revisions;
    private final OrganizationRepository organizations;
    private final OrganizationAuthorizationService authorization;
    private final EnterpriseIdentityRolloutProperties rollout;
    private final FeishuProtocolClient protocol;
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final SecureRandom random = new SecureRandom();

    public FeishuLoginStartService(
            LoginConnectionRepository connections,
            LoginConnectionRevisionRepository revisions,
            OrganizationRepository organizations,
            OrganizationAuthorizationService authorization,
            EnterpriseIdentityRolloutProperties rollout,
            FeishuProtocolClient protocol,
            StringRedisTemplate redis,
            ObjectMapper mapper
    ) {
        this.connections = connections;
        this.revisions = revisions;
        this.organizations = organizations;
        this.authorization = authorization;
        this.rollout = rollout;
        this.protocol = protocol;
        this.redis = redis;
        this.mapper = mapper;
    }

    public boolean supports(String publicHandle) {
        return connections.findByPublicHandle(publicHandle)
                .filter(item -> LoginConnection.FEISHU_ADAPTER_KEY.equals(item.getAdapterKey()))
                .filter(item -> item.getStatus() == LoginConnectionStatus.ACTIVE)
                .filter(item -> item.getActiveRevisionId() != null)
                .isPresent();
    }

    public StartResult start(String publicHandle, String returnTo) {
        if (!rollout.isOidcLoginEnabled()) {
            throw unavailable();
        }
        LoginConnection connection = connections.findByPublicHandle(publicHandle)
                .filter(item -> LoginConnection.FEISHU_ADAPTER_KEY.equals(item.getAdapterKey()))
                .filter(item -> item.getStatus() == LoginConnectionStatus.ACTIVE)
                .filter(item -> item.getActiveRevisionId() != null)
                .filter(item -> item.getOrganizationId() != null
                        && rollout.getOrganizationAllowlist().contains(item.getOrganizationId()))
                .filter(item -> organizations.findById(item.getOrganizationId())
                        .filter(org -> org.getStatus() == OrganizationStatus.ACTIVE).isPresent())
                .orElseThrow(FeishuLoginStartService::unavailable);
        LoginConnectionRevision revision = revisions
                .findByConnectionIdAndId(connection.getId(), connection.getActiveRevisionId())
                .filter(item -> item.getFeishuConfiguration() != null)
                .filter(item -> item.getSecretBindingVersion() != null && item.getSecretBindingVersion() > 0)
                .orElseThrow(FeishuLoginStartService::unavailable);
        FeishuConnectionConfiguration configuration = revision.getFeishuConfiguration();
        URI callback = rollout.callbackUri(publicHandle);
        String state = "f" + token(32);
        String binding = token(32);
        String safeReturnTo = EnterpriseLoginReturnTarget.resolve(returnTo, rollout.callbackBasePath());
        Transaction transaction = new Transaction(state, publicHandle, connection.getId(),
                connection.getOrganizationId(), revision.getId(), callback.toString(), safeReturnTo);
        try {
            redis.opsForValue().set(transactionKey(state), binding + "\n" + mapper.writeValueAsString(transaction),
                    LIFETIME.toSeconds(), TimeUnit.SECONDS);
        } catch (JsonProcessingException | DataAccessException invalid) {
            throw unavailable();
        }
        return new StartResult(protocol.authorizationUri(configuration, callback.toString(), state), binding);
    }

    public StartResult startSelfLink(String publicHandle, String organizationId, String revisionId,
                                     OrganizationOidcSelfLinkService.ActorProof proof) {
        if (!rollout.isOidcSelfLinkEnabled() || !rollout.isOidcLoginEnabled()) {
            throw unavailable();
        }
        LoginConnection connection = connections.findByPublicHandle(publicHandle)
                .filter(item -> LoginConnection.FEISHU_ADAPTER_KEY.equals(item.getAdapterKey()))
                .filter(item -> organizationId.equals(item.getOrganizationId()))
                .filter(item -> item.getStatus() == LoginConnectionStatus.ACTIVE)
                .filter(item -> item.getActiveRevisionId() != null)
                .orElseThrow(FeishuLoginStartService::unavailable);
        LoginConnectionRevision revision = revisions
                .findByConnectionIdAndId(connection.getId(), connection.getActiveRevisionId())
                .filter(item -> item.getFeishuConfiguration() != null)
                .filter(item -> item.getSecretBindingVersion() != null && item.getSecretBindingVersion() > 0)
                .orElseThrow(FeishuLoginStartService::unavailable);
        URI callback = rollout.callbackUri(publicHandle);
        String state = "b" + token(32);
        String binding = token(32);
        SelfLinkTransaction transaction = new SelfLinkTransaction(state, publicHandle, connection.getId(),
                organizationId, revision.getId(), callback.toString(), proof);
        try {
            redis.opsForValue().set(selfLinkKey(state), binding + "\n" + mapper.writeValueAsString(transaction),
                    LIFETIME.toSeconds(), TimeUnit.SECONDS);
        } catch (JsonProcessingException | DataAccessException invalid) {
            throw unavailable();
        }
        return new StartResult(protocol.authorizationUri(revision.getFeishuConfiguration(),
                callback.toString(), state), binding);
    }

    public TrialStartResult startTrial(String organizationId, String connectionId, String revisionId,
                                       String actorId, String returnTo) {
        if (!rollout.isOidcLoginEnabled()) {
            throw unavailable();
        }
        LoginConnection connection = connections.findByOrganizationIdAndId(organizationId, connectionId)
                .filter(item -> LoginConnection.FEISHU_ADAPTER_KEY.equals(item.getAdapterKey()))
                .filter(item -> item.getStatus() != LoginConnectionStatus.DISABLED)
                .filter(item -> item.getOrganizationId() != null
                        && rollout.getOrganizationAllowlist().contains(item.getOrganizationId()))
                .filter(item -> organizations.findById(item.getOrganizationId())
                        .filter(org -> org.getStatus() == OrganizationStatus.ACTIVE).isPresent())
                .orElseThrow(FeishuLoginStartService::unavailable);
        authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        LoginConnectionRevision revision = revisions.findByConnectionIdAndId(connection.getId(), revisionId)
                .filter(item -> item.getFeishuConfiguration() != null)
                .filter(item -> item.getSecretBindingVersion() != null && item.getSecretBindingVersion() > 0)
                .orElseThrow(FeishuLoginStartService::unavailable);
        revisions.findFirstByConnectionIdOrderByRevisionDesc(connection.getId())
                .filter(item -> item.getId().equals(revision.getId()))
                .orElseThrow(FeishuLoginStartService::unavailable);
        URI callback = rollout.callbackUri(connection.getPublicHandle());
        String state = "t" + token(32);
        String binding = token(32);
        String safeReturnTo = EnterpriseLoginReturnTarget.resolve(returnTo, rollout.callbackBasePath());
        TrialTransaction transaction = new TrialTransaction(state, connection.getPublicHandle(), connection.getId(),
                connection.getOrganizationId(), revision.getId(), callback.toString(), safeReturnTo, actorId);
        try {
            redis.opsForValue().set(trialKey(state), binding + "\n" + mapper.writeValueAsString(transaction),
                    LIFETIME.toSeconds(), TimeUnit.SECONDS);
        } catch (JsonProcessingException | DataAccessException invalid) {
            throw unavailable();
        }
        return new TrialStartResult(protocol.authorizationUri(revision.getFeishuConfiguration(),
                callback.toString(), state), binding, connection.getPublicHandle());
    }

    public SelfLinkTransaction consumeSelfLink(String state, String binding) {
        if (!isSelfLinkState(state) || !isOpaqueToken(binding)) {
            throw unavailable();
        }
        String value;
        try {
            value = redis.execute(CONSUME_SCRIPT, List.of(selfLinkKey(state)), binding);
        } catch (DataAccessException failure) {
            throw unavailable();
        }
        if (value == null || "__BINDING_MISMATCH__".equals(value)) {
            throw unavailable();
        }
        try {
            SelfLinkTransaction transaction = mapper.readValue(value, SelfLinkTransaction.class);
            if (!state.equals(transaction.state())) {
                throw unavailable();
            }
            return transaction;
        } catch (JsonProcessingException | DataAccessException invalid) {
            throw unavailable();
        }
    }

    public static boolean isSelfLinkState(String state) {
        return state != null && state.length() == 44 && state.startsWith("b") && isOpaqueToken(state);
    }

    private static String selfLinkKey(String state) {
        return SELF_LINK_KEY_PREFIX + state;
    }

    public TrialTransaction consumeTrial(String state, String binding) {
        if (!isTrialState(state) || !isOpaqueToken(binding)) {
            throw unavailable();
        }
        String value;
        try {
            value = redis.execute(CONSUME_SCRIPT, List.of(trialKey(state)), binding);
        } catch (DataAccessException failure) {
            throw unavailable();
        }
        if (value == null || "__BINDING_MISMATCH__".equals(value)) {
            throw unavailable();
        }
        try {
            TrialTransaction transaction = mapper.readValue(value, TrialTransaction.class);
            if (!state.equals(transaction.state())) {
                throw unavailable();
            }
            return transaction;
        } catch (JsonProcessingException | DataAccessException invalid) {
            throw unavailable();
        }
    }

    public static boolean isTrialState(String state) {
        return state != null && state.length() == 44 && state.startsWith("t") && isOpaqueToken(state);
    }

    private static String trialKey(String state) {
        return TRIAL_KEY_PREFIX + state;
    }

    public Transaction consume(String state, String binding) {
        if (state == null || state.length() != 44 || !state.startsWith("f") || !isOpaqueToken(state)
                || !isOpaqueToken(binding)) {
            throw unavailable();
        }
        String value;
        try {
            value = redis.execute(CONSUME_SCRIPT, List.of(transactionKey(state)), binding);
        } catch (DataAccessException failure) {
            throw unavailable();
        }
        if (value == null || "__BINDING_MISMATCH__".equals(value)) {
            throw unavailable();
        }
        try {
            Transaction transaction = mapper.readValue(value, Transaction.class);
            if (!state.equals(transaction.state())) {
                throw unavailable();
            }
            return transaction;
        } catch (JsonProcessingException | DataAccessException invalid) {
            throw unavailable();
        }
    }

    public static boolean isFeishuState(String state) {
        return state != null && state.length() == 44 && state.startsWith("f") && isOpaqueToken(state);
    }

    private static String transactionKey(String state) {
        return KEY_PREFIX + state;
    }

    private String token(int bytes) {
        byte[] data = new byte[bytes];
        random.nextBytes(data);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }

    private static boolean isOpaqueToken(String value) {
        if (value == null || value.length() < 43 || value.length() > 64) {
            return false;
        }
        return value.codePoints().allMatch(character -> character == '-' || character == '_'
                || character >= 'a' && character <= 'z'
                || character >= 'A' && character <= 'Z'
                || character >= '0' && character <= '9');
    }

    private static IllegalStateException unavailable() {
        return new IllegalStateException("feishu_login_unavailable");
    }

    public record StartResult(URI authorizationUri, String browserBinding) {
        @Override
        public String toString() {
            return "StartResult[redacted]";
        }
    }

    public record SelfLinkTransaction(String state, String publicHandle, String connectionId, String organizationId,
                                      String revisionId, String callbackUri,
                                      OrganizationOidcSelfLinkService.ActorProof selfLink) {
        @Override
        public String toString() {
            return "SelfLinkTransaction[redacted]";
        }
    }

    public record TrialStartResult(URI authorizationUri, String browserBinding, String publicHandle) {
        @Override
        public String toString() {
            return "TrialStartResult[redacted]";
        }
    }

    public record TrialTransaction(String state, String publicHandle, String connectionId, String organizationId,
                                   String revisionId, String callbackUri, String returnTo, String actorId) {
        @Override
        public String toString() {
            return "TrialTransaction[redacted]";
        }
    }

    public record Transaction(String state, String publicHandle, String connectionId, String organizationId,
                              String revisionId, String callbackUri, String returnTo) {
        @Override
        public String toString() {
            return "Transaction[redacted]";
        }
    }
}
