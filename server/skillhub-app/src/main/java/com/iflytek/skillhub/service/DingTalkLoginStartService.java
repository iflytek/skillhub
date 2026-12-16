package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkProtocolClient;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/** Starts and consumes the browser transaction for one DingTalk organization login. */
@Service
public class DingTalkLoginStartService {
    private static final Duration LIFETIME = Duration.ofMinutes(5);
    private static final String KEY_PREFIX = "skillhub:enterprise:dingtalk:transaction:";
    private static final String TRIAL_KEY_PREFIX = "skillhub:enterprise:dingtalk:trial:";
    private static final String SELF_LINK_KEY_PREFIX = "skillhub:enterprise:dingtalk:self-link:";
    static final String LOGIN_STATE_PREFIX = "g";
    static final String SELF_LINK_STATE_PREFIX = "h";
    static final String TRIAL_STATE_PREFIX = "p";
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
    private final DingTalkProtocolClient protocol;
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final IdentityCoreActivation activation;
    private final SecureRandom random = new SecureRandom();

    public DingTalkLoginStartService(
            LoginConnectionRepository connections,
            LoginConnectionRevisionRepository revisions,
            OrganizationRepository organizations,
            OrganizationAuthorizationService authorization,
            EnterpriseIdentityRolloutProperties rollout,
            DingTalkProtocolClient protocol,
            StringRedisTemplate redis,
            ObjectMapper mapper,
            IdentityCoreActivation activation
    ) {
        this.connections = connections;
        this.revisions = revisions;
        this.organizations = organizations;
        this.authorization = authorization;
        this.rollout = rollout;
        this.protocol = protocol;
        this.redis = redis;
        this.mapper = mapper;
        this.activation = activation;
    }

    public boolean supports(String publicHandle) {
        return connections.findByPublicHandle(publicHandle)
                .filter(item -> LoginConnection.DINGTALK_ADAPTER_KEY.equals(item.getAdapterKey()))
                .filter(item -> item.getStatus() == LoginConnectionStatus.ACTIVE)
                .filter(item -> item.getActiveRevisionId() != null)
                .isPresent();
    }

    public StartResult start(String publicHandle, String returnTo) {
        if (!rollout.isOidcLoginEnabled()) {
            throw unavailable();
        }
        LoginConnection connection = connections.findByPublicHandle(publicHandle)
                .filter(item -> LoginConnection.DINGTALK_ADAPTER_KEY.equals(item.getAdapterKey()))
                .filter(item -> item.getStatus() == LoginConnectionStatus.ACTIVE)
                .filter(item -> item.getActiveRevisionId() != null)
                .filter(item -> allowsOrganization(item.getOrganizationId()))
                .orElseThrow(DingTalkLoginStartService::unavailable);
        LoginConnectionRevision revision = revisions
                .findByConnectionIdAndId(connection.getId(), connection.getActiveRevisionId())
                .filter(item -> item.getDingtalkConfiguration() != null)
                .filter(item -> item.getSecretBindingVersion() != null && item.getSecretBindingVersion() > 0)
                .orElseThrow(DingTalkLoginStartService::unavailable);
        URI callback = callbackUri(publicHandle);
        String state = LOGIN_STATE_PREFIX + token(32);
        String binding = token(32);
        String safeReturnTo = safeReturnTo(returnTo);
        Transaction transaction = new Transaction(state, publicHandle, connection.getId(),
                connection.getOrganizationId(), revision.getId(), callback.toString(), safeReturnTo);
        try {
            redis.opsForValue().set(transactionKey(state), binding + "\n" + mapper.writeValueAsString(transaction),
                    LIFETIME.toSeconds(), TimeUnit.SECONDS);
        } catch (JsonProcessingException | DataAccessException invalid) {
            throw unavailable();
        }
        return new StartResult(protocol.authorizationUri(revision.getDingtalkConfiguration(),
                callback.toString(), state), binding);
    }

    public StartResult startSelfLink(String publicHandle, String organizationId, String revisionId,
                                     OrganizationOidcSelfLinkService.ActorProof proof) {
        if (!rollout.isOidcSelfLinkEnabled() || !rollout.isOidcLoginEnabled()
                || !rollout.getOrganizationAllowlist().contains(organizationId)) {
            throw unavailable();
        }
        LoginConnection connection = connections.findByPublicHandle(publicHandle)
                .filter(item -> LoginConnection.DINGTALK_ADAPTER_KEY.equals(item.getAdapterKey()))
                .filter(item -> organizationId.equals(item.getOrganizationId()))
                .filter(item -> item.getStatus() == LoginConnectionStatus.ACTIVE)
                .filter(item -> item.getActiveRevisionId() != null)
                .orElseThrow(DingTalkLoginStartService::unavailable);
        if (!activationActive(organizationId)) {
            throw unavailable();
        }
        LoginConnectionRevision revision = revisions
                .findByConnectionIdAndId(connection.getId(), connection.getActiveRevisionId())
                .filter(item -> item.getDingtalkConfiguration() != null)
                .filter(item -> item.getSecretBindingVersion() != null && item.getSecretBindingVersion() > 0)
                .orElseThrow(DingTalkLoginStartService::unavailable);
        URI callback = callbackUri(publicHandle);
        String state = SELF_LINK_STATE_PREFIX + token(32);
        String binding = token(32);
        SelfLinkTransaction transaction = new SelfLinkTransaction(state, publicHandle, connection.getId(),
                organizationId, revision.getId(), callback.toString(), proof);
        try {
            redis.opsForValue().set(selfLinkKey(state), binding + "\n" + mapper.writeValueAsString(transaction),
                    LIFETIME.toSeconds(), TimeUnit.SECONDS);
        } catch (JsonProcessingException | DataAccessException invalid) {
            throw unavailable();
        }
        return new StartResult(protocol.authorizationUri(revision.getDingtalkConfiguration(),
                callback.toString(), state), binding);
    }

    public TrialStartResult startTrial(String organizationId, String connectionId, String revisionId,
                                       String actorId, String returnTo) {
        if (!rollout.isOidcLoginEnabled() || !rollout.getOrganizationAllowlist().contains(organizationId)) {
            throw unavailable();
        }
        LoginConnection connection = connections.findByOrganizationIdAndId(organizationId, connectionId)
                .filter(item -> LoginConnection.DINGTALK_ADAPTER_KEY.equals(item.getAdapterKey()))
                .filter(item -> item.getStatus() != LoginConnectionStatus.DISABLED)
                .filter(item -> organizationId.equals(item.getOrganizationId()))
                .orElseThrow(DingTalkLoginStartService::unavailable);
        organizations.findById(organizationId)
                .filter(org -> org.getStatus() == OrganizationStatus.ACTIVE)
                .orElseThrow(DingTalkLoginStartService::unavailable);
        if (!activationActive(organizationId)) {
            throw unavailable();
        }
        authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        LoginConnectionRevision revision = revisions.findByConnectionIdAndId(connection.getId(), revisionId)
                .filter(item -> item.getDingtalkConfiguration() != null)
                .filter(item -> item.getSecretBindingVersion() != null && item.getSecretBindingVersion() > 0)
                .orElseThrow(DingTalkLoginStartService::unavailable);
        revisions.findFirstByConnectionIdOrderByRevisionDesc(connection.getId())
                .filter(item -> item.getId().equals(revision.getId()))
                .orElseThrow(DingTalkLoginStartService::unavailable);
        URI callback = callbackUri(connection.getPublicHandle());
        String state = TRIAL_STATE_PREFIX + token(32);
        String binding = token(32);
        TrialTransaction transaction = new TrialTransaction(state, connection.getPublicHandle(), connection.getId(),
                organizationId, revision.getId(), callback.toString(), safeReturnTo(returnTo), actorId);
        try {
            redis.opsForValue().set(trialKey(state), binding + "\n" + mapper.writeValueAsString(transaction),
                    LIFETIME.toSeconds(), TimeUnit.SECONDS);
        } catch (JsonProcessingException | DataAccessException invalid) {
            throw unavailable();
        }
        return new TrialStartResult(protocol.authorizationUri(revision.getDingtalkConfiguration(),
                callback.toString(), state), binding, connection.getPublicHandle());
    }

    public Transaction consume(String state, String binding) {
        if (!isDingtalkState(state) || !isOpaqueToken(binding)) {
            throw unavailable();
        }
        return consumeValue(state, binding, transactionKey(state), Transaction.class);
    }

    public SelfLinkTransaction consumeSelfLink(String state, String binding) {
        if (!isSelfLinkState(state) || !isOpaqueToken(binding)) {
            throw unavailable();
        }
        return consumeValue(state, binding, selfLinkKey(state), SelfLinkTransaction.class);
    }

    public TrialTransaction consumeTrial(String state, String binding) {
        if (!isTrialState(state) || !isOpaqueToken(binding)) {
            throw unavailable();
        }
        return consumeValue(state, binding, trialKey(state), TrialTransaction.class);
    }

    private <T> T consumeValue(String state, String binding, String key, Class<T> type) {
        String value;
        try {
            value = redis.execute(CONSUME_SCRIPT, List.of(key), binding);
        } catch (DataAccessException failure) {
            throw unavailable();
        }
        if (value == null || "__BINDING_MISMATCH__".equals(value)) {
            throw unavailable();
        }
        try {
            Object transaction = mapper.readValue(value, type);
            String returnedState;
            if (transaction instanceof Transaction item) {
                returnedState = item.state();
            } else if (transaction instanceof SelfLinkTransaction item) {
                returnedState = item.state();
            } else if (transaction instanceof TrialTransaction item) {
                returnedState = item.state();
            } else {
                throw unavailable();
            }
            if (!state.equals(returnedState)) {
                throw unavailable();
            }
            return type.cast(transaction);
        } catch (JsonProcessingException | DataAccessException invalid) {
            throw unavailable();
        }
    }

    public static boolean isSelfLinkState(String state) {
        return state != null && state.length() == 44 && state.startsWith(SELF_LINK_STATE_PREFIX)
                && isOpaqueToken(state);
    }

    public static boolean isTrialState(String state) {
        return state != null && state.length() == 44 && state.startsWith(TRIAL_STATE_PREFIX)
                && isOpaqueToken(state);
    }

    public static boolean isDingtalkState(String state) {
        return state != null && state.length() == 44 && state.startsWith(LOGIN_STATE_PREFIX)
                && isOpaqueToken(state);
    }

    private static String transactionKey(String state) {
        return KEY_PREFIX + state;
    }

    private static String selfLinkKey(String state) {
        return SELF_LINK_KEY_PREFIX + state;
    }

    private static String trialKey(String state) {
        return TRIAL_KEY_PREFIX + state;
    }

    private URI callbackUri(String publicHandle) {
        try {
            return rollout.callbackUri(publicHandle);
        } catch (RuntimeException unavailable) {
            throw unavailable();
        }
    }

    private String safeReturnTo(String returnTo) {
        try {
            return EnterpriseLoginReturnTarget.resolve(returnTo, rollout.callbackBasePath());
        } catch (RuntimeException unavailable) {
            throw unavailable();
        }
    }

    private boolean allowsOrganization(String organizationId) {
        if (organizationId == null || !rollout.getOrganizationAllowlist().contains(organizationId)
                || !activationActive(organizationId)) {
            return false;
        }
        return organizations.findById(organizationId)
                .filter(org -> org.getStatus() == OrganizationStatus.ACTIVE).isPresent();
    }

    private boolean activationActive(String organizationId) {
        return activation.modeFor(Optional.of(organizationId)) == IdentityCoreMode.ACTIVE;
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
        return new IllegalStateException("dingtalk_login_unavailable");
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
