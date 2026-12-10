package com.iflytek.skillhub.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.oidc.OidcConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.oidc.OidcLoginProtocolClient;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.service.OrganizationOidcSelfLinkService.ActorProof;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/** Creates one-time, browser-bound enterprise OIDC authorization transactions. */
@Service
public class EnterpriseLoginStartService {
    private static final long TRANSACTION_TTL_SECONDS = 300;
    private static final String TRANSACTION_KEY_PREFIX = "skillhub:enterprise:oidc:tx:";
    private static final String SELF_LINK_TRANSACTION_KEY_PREFIX = "skillhub:enterprise:oidc:self-link:tx:";
    private static final String ORIGINAL_PROOF_KEY_PREFIX = "skillhub:enterprise:oidc:saml-link:tx:";
    private static final DefaultRedisScript<String> CONSUME_SCRIPT = new DefaultRedisScript<>(
            "local v=redis.call('get',KEYS[1]); "
                    + "if not v then return nil end; "
                    + "local prefix=ARGV[1] .. '\\n'; "
                    + "if string.sub(v,1,string.len(prefix)) ~= prefix then return '__BINDING_MISMATCH__' end; "
                    + "redis.call('del',KEYS[1]); return string.sub(v,string.len(prefix)+1)",
            String.class);

    private final LoginConnectionRepository connections;
    private final LoginConnectionRevisionRepository revisions;
    private final OrganizationRepository organizations;
    private final EnterpriseIdentityRolloutProperties rollout;
    private final OidcLoginProtocolClient oidc;
    private final ObjectMapper mapper;
    private final StringRedisTemplate redis;
    private final SecureRandom random = new SecureRandom();

    public EnterpriseLoginStartService(
            LoginConnectionRepository connections,
            LoginConnectionRevisionRepository revisions,
            OrganizationRepository organizations,
            EnterpriseIdentityRolloutProperties rollout,
            OidcLoginProtocolClient oidc,
            ObjectMapper mapper,
            StringRedisTemplate redis
    ) {
        this.connections = connections;
        this.revisions = revisions;
        this.organizations = organizations;
        this.rollout = rollout;
        this.oidc = oidc;
        this.mapper = mapper;
        this.redis = redis;
    }

    public StartResult start(String publicHandle, String returnTo, boolean reauthenticate) {
        return start(publicHandle, returnTo, reauthenticate, null, null, null, null);
    }

    StartResult startSelfLink(String publicHandle, String organizationId, String revisionId, ActorProof proof) {
        return start(publicHandle, OrganizationOidcSelfLinkService.ORGANIZATIONS_DESTINATION,
                true, organizationId, revisionId, proof, null);
    }

    StartResult startOriginalProof(String publicHandle, SamlOriginalAccountProofService.OidcChallenge challenge) {
        return start(publicHandle, OrganizationOidcSelfLinkService.ORGANIZATIONS_DESTINATION, true,
                challenge.binding().organizationId(), challenge.source().revisionId(), null, challenge);
    }

    private StartResult start(String publicHandle, String returnTo, boolean reauthenticate,
                              String expectedOrganization, String expectedRevision, ActorProof selfLink,
                              SamlOriginalAccountProofService.OidcChallenge challenge) {
        if (!rollout.isOidcLoginEnabled()) {
            throw unavailable();
        }
        LoginConnection connection = connections.findByPublicHandle(publicHandle)
                .filter(item -> LoginConnection.OIDC_ADAPTER_KEY.equals(item.getAdapterKey()))
                .filter(item -> item.getStatus() == LoginConnectionStatus.ACTIVE)
                .filter(item -> item.getActiveRevisionId() != null)
                .orElseThrow(this::unavailable);
        if (connection.getOrganizationId() == null
                || !rollout.getOrganizationAllowlist().contains(connection.getOrganizationId())
                || organizations.findById(connection.getOrganizationId())
                .filter(item -> item.getStatus() == OrganizationStatus.ACTIVE).isEmpty()) {
            throw unavailable();
        }
        if (expectedOrganization != null && (!expectedOrganization.equals(connection.getOrganizationId())
                || !expectedRevision.equals(connection.getActiveRevisionId()))) {
            throw OrganizationOidcSelfLinkService.unavailable();
        }
        LoginConnectionRevision revision = revisions.findById(connection.getActiveRevisionId())
                .orElseThrow(this::unavailable);
        OidcConnectionConfiguration config = revision.getConfiguration();
        if (revision.getSecretBindingVersion() == null || revision.getSecretBindingVersion() <= 0) {
            throw unavailable();
        }
        OidcLoginProtocolClient.ProviderMetadata metadata = oidc.metadata(config);
        URI callback = rollout.callbackUri(publicHandle);
        // Isolate all three purposes, including from readers deployed before a purpose was introduced.
        String prefix = challenge != null ? "r" : selfLink != null ? "s" : "";
        String state = prefix + token(32);
        String nonce = token(32);
        String verifier = token(48);
        String binding = token(32);
        String safeReturnTo = EnterpriseLoginReturnTarget.resolve(returnTo, rollout.callbackBasePath());
        EnterpriseLoginTransaction transaction = new EnterpriseLoginTransaction(
                state, publicHandle, connection.getId(), connection.getOrganizationId(), revision.getId(),
                nonce, verifier, challenge == null ? binding : null, callback.toString(), safeReturnTo, selfLink, challenge);
        String key = transactionKey(state);
        String owner = challenge == null ? binding : proofOwner(binding, publicHandle,
                challenge.binding().actor().sessionHash(), challenge.binding().actor().userId());
        try {
            redis.opsForValue().set(key, owner + "\n" + mapper.writeValueAsString(transaction),
                    TRANSACTION_TTL_SECONDS, TimeUnit.SECONDS);
            URI authorization = authorizationUri(metadata.authorizationEndpoint(), config.clientId(), callback,
                    state, nonce, verifier, reauthenticate, selfLink != null || challenge != null);
            return new StartResult(authorization, binding, transaction);
        } catch (JsonProcessingException invalid) {
            throw unavailable();
        }
    }

    public EnterpriseLoginTransaction consume(String state, String binding) {
        if (!isOpaqueToken(state) || !isOpaqueToken(binding) || isOriginalProofState(state)) {
            throw unavailable();
        }
        return consumeOwned(state, binding);
    }

    EnterpriseLoginTransaction consumeOriginalProof(String state, String binding, String publicHandle,
                                                     OrganizationOidcSelfLinkService.BrowserActor actor) {
        if (!isOriginalProofState(state) || !isOpaqueToken(binding)) {
            throw unavailable();
        }
        return consumeOwned(state, proofOwner(binding, publicHandle, actor.sessionHash(), actor.userId()));
    }

    private static String proofOwner(String binding, String publicHandle, String sessionHash, String userId) {
        return codeChallenge(binding + ":" + sessionHash + ":" + parameter(publicHandle, userId));
    }

    private EnterpriseLoginTransaction consumeOwned(String state, String owner) {
        String value = redis.execute(CONSUME_SCRIPT, List.of(transactionKey(state)), owner);
        if (value == null || "__BINDING_MISMATCH__".equals(value)) {
            throw unavailable();
        }
        try {
            var transaction = mapper.readValue(value, EnterpriseLoginTransaction.class);
            if (!state.equals(transaction.state()) || isSelfLinkState(state) != (transaction.selfLink() != null)
                    || isOriginalProofState(state) != (transaction.originalProof() != null)) {
                throw unavailable();
            }
            return transaction;
        } catch (JsonProcessingException invalid) {
            throw unavailable();
        }
    }

    private static String transactionKey(String state) {
        if (isOriginalProofState(state)) {
            return ORIGINAL_PROOF_KEY_PREFIX + state;
        }
        return (isSelfLinkState(state) ? SELF_LINK_TRANSACTION_KEY_PREFIX : TRANSACTION_KEY_PREFIX) + state;
    }

    private static boolean isSelfLinkState(String state) {
        return state.length() == 44 && state.startsWith("s");
    }

    public static boolean isOriginalProofState(String state) {
        return state != null && state.length() == 44 && state.startsWith("r") && isOpaqueToken(state);
    }

    private static URI authorizationUri(URI endpoint, String clientId, URI callback,
                                        String state, String nonce, String verifier,
                                        boolean reauthenticate, boolean requireAuthTime) {
        String query = String.join("&",
                parameter("response_type", "code"),
                parameter("client_id", clientId),
                parameter("redirect_uri", callback.toString()),
                parameter("scope", "openid profile email"),
                parameter("state", state),
                parameter("nonce", nonce),
                parameter("code_challenge", codeChallenge(verifier)),
                parameter("code_challenge_method", "S256"));
        if (reauthenticate) {
            query += "&" + parameter("prompt", "login");
        }
        if (requireAuthTime) {
            query += "&" + parameter("max_age", "0");
        }
        return URI.create(endpoint + (endpoint.getQuery() == null ? "?" : "&") + query);
    }

    private static String parameter(String key, String value) {
        return URLEncoder.encode(key, StandardCharsets.UTF_8) + "="
                + URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private String token(int bytes) {
        byte[] data = new byte[bytes];
        random.nextBytes(data);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }

    private static boolean isOpaqueToken(String value) {
        return value != null && value.length() >= 43 && value.length() <= 64
                && value.codePoints().allMatch(character -> character == '-'
                || character == '_' || character >= 'a' && character <= 'z'
                || character >= 'A' && character <= 'Z' || character >= '0' && character <= '9');
    }

    private static String codeChallenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    private IllegalStateException unavailable() {
        return new IllegalStateException("enterprise login unavailable");
    }

    public record StartResult(URI authorizationUri, String browserBinding,
                              EnterpriseLoginTransaction transaction) {}

    public record EnterpriseLoginTransaction(String state, String publicHandle, String connectionId,
                                             String organizationId, String revisionId, String nonce,
                                             String codeVerifier, String browserBinding, String redirectUri,
                                             String returnTo,
                                             @JsonInclude(JsonInclude.Include.NON_NULL) ActorProof selfLink,
                                             @JsonInclude(JsonInclude.Include.NON_NULL)
                                             SamlOriginalAccountProofService.OidcChallenge originalProof) {}
}
