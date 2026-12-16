package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;

import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkProtocolClient;
import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkProtocolException;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretReader;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.Assurance;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository.ProbeOutcome;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Completes one DingTalk authorization and hands a protocol-neutral assertion to login confirmation. */
@Service
public class DingTalkLoginCallbackService {
    private static final Logger log = LoggerFactory.getLogger(DingTalkLoginCallbackService.class);
    private static final String IDENTITY_AUTHORITY_PREFIX = "https://api.dingtalk.com/apps/";
    static final Assurance DINGTALK_ASSURANCE = new Assurance("dingtalk.user_access_token");

    private final DingTalkLoginStartService transactions;
    private final LoginConnectionRepository connections;
    private final LoginConnectionRevisionRepository revisions;
    private final OrganizationRepository organizations;
    private final LoginConnectionSecretReader secrets;
    private final DingTalkProtocolClient protocol;
    private final EnterpriseLoginConfirmationStore confirmations;
    private final EnterpriseIdentityRolloutProperties rollout;
    private final IdentityCoreActivation activation;
    private final OrganizationAuthorizationService authorization;
    private final LoginConnectionProbeRepository probes;
    private final RequestIdAccessor requestIds;
    private final DingTalkSelfLinkService selfLinks;
    private final DingTalkLoginAudit audit;
    private final TransactionTemplate recordingTransactions;
    private final Clock clock;

    public DingTalkLoginCallbackService(
            DingTalkLoginStartService transactions,
            LoginConnectionRepository connections,
            LoginConnectionRevisionRepository revisions,
            OrganizationRepository organizations,
            LoginConnectionSecretReader secrets,
            DingTalkProtocolClient protocol,
            EnterpriseLoginConfirmationStore confirmations,
            EnterpriseIdentityRolloutProperties rollout,
            IdentityCoreActivation activation,
            OrganizationAuthorizationService authorization,
            LoginConnectionProbeRepository probes,
            RequestIdAccessor requestIds,
            DingTalkSelfLinkService selfLinks,
            DingTalkLoginAudit audit,
            PlatformTransactionManager transactionManager,
            Clock clock
    ) {
        this.transactions = transactions;
        this.connections = connections;
        this.revisions = revisions;
        this.organizations = organizations;
        this.secrets = secrets;
        this.protocol = protocol;
        this.confirmations = confirmations;
        this.rollout = rollout;
        this.activation = activation;
        this.authorization = authorization;
        this.probes = probes;
        this.requestIds = requestIds;
        this.selfLinks = selfLinks;
        this.audit = audit;
        this.recordingTransactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    public EnterpriseLoginConfirmationStore.Ticket prepare(String publicHandle, String state, String code,
                                                           String binding) {
        DingTalkLoginStartService.Transaction transaction = transactions.consume(state, binding);
        try {
            requireCallback(publicHandle, transaction.publicHandle(), transaction.callbackUri(), code);
            return complete(publicHandle, transaction.connectionId(), transaction.organizationId(),
                    transaction.revisionId(), transaction.callbackUri(), transaction.returnTo(), code, null);
        } catch (RuntimeException rejected) {
            audit.loginRejected(null, transaction.organizationId(), transaction.connectionId(),
                    transaction.revisionId(), DingTalkLoginAudit.failureCategory(rejected));
            throw rejected;
        }
    }

    public EnterpriseLoginConfirmationStore.Ticket prepareSelfLink(String publicHandle, String state, String code,
                                                                   String binding, HttpServletRequest request) {
        DingTalkLoginStartService.SelfLinkTransaction transaction = transactions.consumeSelfLink(state, binding);
        try {
            requireCallback(publicHandle, transaction.publicHandle(), transaction.callbackUri(), code);
            selfLinks.requireProof(transaction.organizationId(), transaction.selfLink(), request);
            return complete(publicHandle, transaction.connectionId(), transaction.organizationId(),
                    transaction.revisionId(), transaction.callbackUri(), null, code, transaction.selfLink());
        } catch (RuntimeException rejected) {
            audit.linkRejected(transaction.selfLink() == null ? null : transaction.selfLink().userId(),
                    transaction.organizationId(), transaction.connectionId(), transaction.revisionId(),
                    DingTalkLoginAudit.failureCategory(rejected));
            throw rejected;
        }
    }

    private static void requireCallback(String publicHandle, String transactionHandle, String callbackUri,
                                        String code) {
        if (!publicHandle.equals(transactionHandle) || code == null || code.isBlank()) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
    }

    private EnterpriseLoginConfirmationStore.Ticket complete(
            String publicHandle, String connectionId, String organizationId, String revisionId,
            String callbackUri, String returnTo, String code,
            OrganizationOidcSelfLinkService.ActorProof selfLink) {
        if (!callbackUri.equals(callbackUri(publicHandle))) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        LoginConnection connection = connections.findByPublicHandle(publicHandle)
                .filter(item -> LoginConnection.DINGTALK_ADAPTER_KEY.equals(item.getAdapterKey()))
                .filter(item -> item.getId().equals(connectionId))
                .filter(item -> item.getOrganizationId().equals(organizationId))
                .filter(item -> item.getStatus() == LoginConnectionStatus.ACTIVE)
                .filter(item -> revisionId.equals(item.getActiveRevisionId()))
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        organizations.findById(organizationId)
                .filter(org -> org.getStatus() == OrganizationStatus.ACTIVE)
                .filter(org -> rollout.allowsOidcLogin(organizationId))
                .filter(org -> activation.modeFor(Optional.of(organizationId)) == IdentityCoreMode.ACTIVE)
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        LoginConnectionRevision revision = revisions
                .findByConnectionIdAndId(connection.getId(), revisionId)
                .filter(item -> item.getDingtalkConfiguration() != null)
                .filter(item -> item.getSecretBindingVersion() != null && item.getSecretBindingVersion() > 0)
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        DingTalkConnectionConfiguration configuration = revision.getDingtalkConfiguration();
        String secret = secrets.read(connection.getOrganizationId(), connection.getId(),
                        revision.getSecretBindingVersion())
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        String accessToken = protocol.exchangeCode(configuration, secret, code);
        DingTalkProtocolClient.DingTalkUser user = protocol.userInfo(configuration, accessToken);
        final String unionId;
        try {
            unionId = EnterpriseDingTalkConnectionService.validateSubject(user.unionId());
        } catch (IllegalArgumentException invalid) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        try {
            protocol.verifyEnterpriseMember(configuration, secret, unionId,
                    cacheScope(organizationId, connectionId, revisionId, revision.getSecretBindingVersion()));
        } catch (RuntimeException rejected) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        IdentityAssertion assertion = new IdentityAssertion(
                Optional.of(connection.getOrganizationId()),
                connection.getId(),
                URI.create(IDENTITY_AUTHORITY_PREFIX + configuration.appKey()),
                new SubjectRef(SubjectType.DINGTALK, unionId),
                Optional.empty(),
                Optional.empty(),
                Optional.ofNullable(user.displayName()),
                Optional.ofNullable(user.avatarUrl()),
                Set.of(DINGTALK_ASSURANCE),
                clock.instant(),
                Map.of()
        );
        return confirmations.save(new EnterpriseLoginConfirmationStore.PendingLogin(
                publicHandle, revision.getId(), returnTo, assertion, accountName(user, unionId), selfLink));
    }

    public TrialResult completeTrial(String publicHandle, String state, String code, String binding, String actorId) {
        DingTalkLoginStartService.TrialTransaction transaction = transactionsOrThrow(state, binding);
        if (actorId == null || !actorId.equals(transaction.actorId())
                || !publicHandle.equals(transaction.publicHandle()) || code == null || code.isBlank()
                || !transaction.callbackUri().equals(callbackUri(publicHandle))
                || !rollout.allowsOidcLogin(transaction.organizationId())
                || activation.modeFor(Optional.of(transaction.organizationId())) != IdentityCoreMode.ACTIVE) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        authorization.requireAllowed(transaction.organizationId(), actorId, MANAGE_LOGIN_CONNECTIONS);
        LoginConnection connection = connections.findByOrganizationIdAndId(
                        transaction.organizationId(), transaction.connectionId())
                .filter(item -> LoginConnection.DINGTALK_ADAPTER_KEY.equals(item.getAdapterKey()))
                .filter(item -> item.getStatus() != LoginConnectionStatus.DISABLED)
                .filter(item -> transaction.organizationId().equals(item.getOrganizationId()))
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        organizations.findById(transaction.organizationId())
                .filter(org -> org.getStatus() == OrganizationStatus.ACTIVE)
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        LoginConnectionRevision revision = revisions
                .findByConnectionIdAndId(connection.getId(), transaction.revisionId())
                .filter(item -> item.getDingtalkConfiguration() != null)
                .filter(item -> item.getSecretBindingVersion() != null && item.getSecretBindingVersion() > 0)
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        DingTalkConnectionConfiguration configuration = revision.getDingtalkConfiguration();
        String secret = secrets.read(connection.getOrganizationId(), connection.getId(),
                        revision.getSecretBindingVersion())
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        String failureReason = null;
        String maskedSubject = null;
        try {
            String accessToken = protocol.exchangeCode(configuration, secret, code);
            DingTalkProtocolClient.DingTalkUser user = protocol.userInfo(configuration, accessToken);
            String unionId = EnterpriseDingTalkConnectionService.validateSubject(user.unionId());
            protocol.verifyEnterpriseMember(configuration, secret, unionId,
                    cacheScope(transaction.organizationId(), connection.getId(), revision.getId(),
                            revision.getSecretBindingVersion()));
            maskedSubject = mask(unionId);
        } catch (RuntimeException failed) {
            failureReason = failureCode(failed);
        }
        String masked = maskedSubject;
        String reason = failureReason;
        recordingTransactions.execute(status -> {
            LoginConnection current = connections.findByOrganizationIdAndId(
                            transaction.organizationId(), transaction.connectionId())
                    .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
            LoginConnectionRevision currentRevision = revisions
                    .findByConnectionIdAndId(current.getId(), transaction.revisionId())
                    .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
            Instant checkedAt = clock.instant();
            String outcome = reason == null ? "SUCCEEDED" : "FAILED";
            if (reason == null) {
                current.recordSuccessfulTest(currentRevision.getId(), checkedAt);
            } else {
                current.recordFailedTest(currentRevision.getId(), checkedAt);
            }
            probes.record(transaction.organizationId(), current.getId(), currentRevision.getId(),
                    requestIds.current(), checkedAt, new ProbeOutcome(outcome, reason, checkedAt, masked, requestIds.current()));
            return null;
        });
        if (failureReason != null) {
            audit.trialCompleted(actorId, transaction.organizationId(), connection.getId(), revision.getId(),
                    false, failureReason, null);
            log.warn("DingTalk live trial failed: reason={}", failureReason);
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        audit.trialCompleted(actorId, transaction.organizationId(), connection.getId(), revision.getId(),
                true, "success", maskedSubject);
        return new TrialResult(transaction.returnTo(), maskedSubject);
    }

    private String callbackUri(String publicHandle) {
        try {
            return rollout.callbackUri(publicHandle).toString();
        } catch (RuntimeException unavailable) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
    }

    private static String cacheScope(String organizationId, String connectionId, String revisionId, long secretVersion) {
        return organizationId + ":" + connectionId + ":" + revisionId + ":" + secretVersion;
    }

    private DingTalkLoginStartService.TrialTransaction transactionsOrThrow(String state, String binding) {
        try {
            return transactions.consumeTrial(state, binding);
        } catch (RuntimeException rejected) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
    }

    private static String failureCode(RuntimeException failed) {
        return DingTalkLoginAudit.failureCategory(failed).toUpperCase(Locale.ROOT);
    }

    private static String mask(String subject) {
        return subject.length() <= 8 ? "DingTalk user"
                : subject.substring(0, 4) + "…" + subject.substring(subject.length() - 4);
    }

    private static String accountName(DingTalkProtocolClient.DingTalkUser user, String unionId) {
        if (user.displayName() != null && !user.displayName().isBlank()) {
            return user.displayName();
        }
        return mask(unionId);
    }

    public record TrialResult(String returnTo, String maskedSubject) {
        @Override
        public String toString() {
            return "TrialResult[redacted]";
        }
    }
}
