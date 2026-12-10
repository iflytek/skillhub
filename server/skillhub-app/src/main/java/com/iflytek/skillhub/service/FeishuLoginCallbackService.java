package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.feishu.FeishuConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.feishu.FeishuProtocolClient;
import com.iflytek.skillhub.auth.connection.feishu.FeishuProtocolException;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretReader;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;

import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository.ProbeOutcome;
import com.iflytek.skillhub.auth.federation.core.Assurance;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import jakarta.servlet.http.HttpServletRequest;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Completes one Feishu authorization and hands a protocol-neutral assertion to the login confirmation flow. */
@Service
public class FeishuLoginCallbackService {
    private static final Logger log = LoggerFactory.getLogger(FeishuLoginCallbackService.class);
    static final Assurance FEISHU_ASSURANCE = new Assurance("feishu.user_access_token");

    private final FeishuLoginStartService transactions;
    private final LoginConnectionRepository connections;
    private final LoginConnectionRevisionRepository revisions;
    private final OrganizationRepository organizations;
    private final LoginConnectionSecretReader secrets;
    private final FeishuProtocolClient protocol;
    private final EnterpriseLoginConfirmationStore confirmations;
    private final EnterpriseIdentityRolloutProperties rollout;
    private final OrganizationAuthorizationService authorization;
    private final LoginConnectionProbeRepository probes;
    private final RequestIdAccessor requestIds;
    private final FeishuSelfLinkService selfLinks;
    private final TransactionTemplate recordingTransactions;
    private final Clock clock;

    public FeishuLoginCallbackService(
            FeishuLoginStartService transactions,
            LoginConnectionRepository connections,
            LoginConnectionRevisionRepository revisions,
            OrganizationRepository organizations,
            LoginConnectionSecretReader secrets,
            FeishuProtocolClient protocol,
            EnterpriseLoginConfirmationStore confirmations,
            EnterpriseIdentityRolloutProperties rollout,
            OrganizationAuthorizationService authorization,
            LoginConnectionProbeRepository probes,
            RequestIdAccessor requestIds,
            FeishuSelfLinkService selfLinks,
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
        this.authorization = authorization;
        this.probes = probes;
        this.requestIds = requestIds;
        this.selfLinks = selfLinks;
        this.recordingTransactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    public EnterpriseLoginConfirmationStore.Ticket prepare(String publicHandle, String state, String code,
                                                           String binding) {
        FeishuLoginStartService.Transaction transaction = transactions.consume(state, binding);
        requireCallback(publicHandle, transaction.publicHandle(), transaction.callbackUri(), code);
        return complete(publicHandle, transaction.connectionId(), transaction.organizationId(),
                transaction.revisionId(), transaction.callbackUri(), transaction.returnTo(), code, null);
    }

    public EnterpriseLoginConfirmationStore.Ticket prepareSelfLink(String publicHandle, String state, String code,
                                                                   String binding, HttpServletRequest request) {
        FeishuLoginStartService.SelfLinkTransaction transaction = transactions.consumeSelfLink(state, binding);
        requireCallback(publicHandle, transaction.publicHandle(), transaction.callbackUri(), code);
        selfLinks.requireProof(transaction.organizationId(), transaction.selfLink(), request);
        return complete(publicHandle, transaction.connectionId(), transaction.organizationId(),
                transaction.revisionId(), transaction.callbackUri(), null, code, transaction.selfLink());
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
        if (!callbackUri.equals(rollout.callbackUri(publicHandle).toString())) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        LoginConnection connection = connections.findByPublicHandle(publicHandle)
                .filter(item -> LoginConnection.FEISHU_ADAPTER_KEY.equals(item.getAdapterKey()))
                .filter(item -> item.getId().equals(connectionId))
                .filter(item -> item.getOrganizationId().equals(organizationId))
                .filter(item -> item.getStatus() == LoginConnectionStatus.ACTIVE)
                .filter(item -> revisionId.equals(item.getActiveRevisionId()))
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        organizations.findById(organizationId)
                .filter(org -> org.getStatus() == OrganizationStatus.ACTIVE)
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        LoginConnectionRevision revision = revisions
                .findByConnectionIdAndId(connection.getId(), revisionId)
                .filter(item -> item.getFeishuConfiguration() != null)
                .filter(item -> item.getSecretBindingVersion() != null && item.getSecretBindingVersion() > 0)
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        FeishuConnectionConfiguration configuration = revision.getFeishuConfiguration();
        String secret = secrets.read(connection.getOrganizationId(), connection.getId(),
                        revision.getSecretBindingVersion())
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        String accessToken = protocol.exchangeCode(configuration, secret, code, callbackUri);
        FeishuProtocolClient.FeishuUser user = protocol.userInfo(configuration, accessToken);
        if (user.openId() == null || !configuration.allowsTenant(user.tenantKey())) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        final String openId;
        try {
            openId = EnterpriseFeishuConnectionService.validateSubject(user.openId());
        } catch (IllegalArgumentException invalid) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        IdentityAssertion assertion = new IdentityAssertion(
                Optional.of(connection.getOrganizationId()),
                connection.getId(),
                URI.create("https://open.feishu.cn/apps/" + configuration.appId()),
                new SubjectRef(SubjectType.FEISHU, openId),
                Optional.empty(),
                Optional.empty(),
                Optional.ofNullable(user.displayName()),
                Optional.ofNullable(user.avatarUrl()),
                Set.of(FEISHU_ASSURANCE),
                clock.instant(),
                Map.of()
        );
        return confirmations.save(new EnterpriseLoginConfirmationStore.PendingLogin(
                publicHandle, revision.getId(), returnTo, assertion, accountName(user), selfLink));
    }

    public TrialResult completeTrial(String publicHandle, String state, String code, String binding, String actorId) {
        FeishuLoginStartService.TrialTransaction transaction = transactionsOrThrow(state, binding);
        if (actorId == null || !actorId.equals(transaction.actorId())
                || !publicHandle.equals(transaction.publicHandle()) || code == null || code.isBlank()
                || !transaction.callbackUri().equals(rollout.callbackUri(publicHandle).toString())) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        authorization.requireAllowed(transaction.organizationId(), actorId, MANAGE_LOGIN_CONNECTIONS);
        LoginConnection connection = connections.findByOrganizationIdAndId(
                        transaction.organizationId(), transaction.connectionId())
                .filter(item -> LoginConnection.FEISHU_ADAPTER_KEY.equals(item.getAdapterKey()))
                .filter(item -> item.getStatus() != LoginConnectionStatus.DISABLED)
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        LoginConnectionRevision revision = revisions
                .findByConnectionIdAndId(connection.getId(), transaction.revisionId())
                .filter(item -> item.getFeishuConfiguration() != null)
                .filter(item -> item.getSecretBindingVersion() != null && item.getSecretBindingVersion() > 0)
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        FeishuConnectionConfiguration configuration = revision.getFeishuConfiguration();
        String secret = secrets.read(connection.getOrganizationId(), connection.getId(),
                        revision.getSecretBindingVersion())
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        String failureReason = null;
        String maskedSubject = null;
        try {
            String accessToken = protocol.exchangeCode(configuration, secret, code, transaction.callbackUri());
            FeishuProtocolClient.FeishuUser user = protocol.userInfo(configuration, accessToken);
            if (user.openId() == null || !configuration.allowsTenant(user.tenantKey())) {
                throw new FeishuProtocolException("feishu_identity_rejected");
            }
            String openId = EnterpriseFeishuConnectionService.validateSubject(user.openId());
            maskedSubject = mask(openId);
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
            log.warn("Feishu live trial failed: reason={}", failureReason);
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        return new TrialResult(transaction.returnTo(), maskedSubject);
    }

    private FeishuLoginStartService.TrialTransaction transactionsOrThrow(String state, String binding) {
        try {
            return transactions.consumeTrial(state, binding);
        } catch (RuntimeException rejected) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
    }

    private static String failureCode(RuntimeException failed) {
        String message = failed.getMessage();
        if (message == null || message.isBlank()) {
            return "UNAVAILABLE";
        }
        String normalized = message.replaceAll("[^A-Za-z0-9._-]", "_");
        return normalized.substring(0, Math.min(64, normalized.length()));
    }

    private static String mask(String subject) {
        return subject.length() <= 8 ? "Feishu user"
                : subject.substring(0, 4) + "…" + subject.substring(subject.length() - 4);
    }

    private static String accountName(FeishuProtocolClient.FeishuUser user) {
        if (user.displayName() != null && !user.displayName().isBlank()) {
            return user.displayName();
        }
        return mask(user.openId());
    }

    public record TrialResult(String returnTo, String maskedSubject) {
        @Override
        public String toString() {
            return "TrialResult[redacted]";
        }
    }
}
