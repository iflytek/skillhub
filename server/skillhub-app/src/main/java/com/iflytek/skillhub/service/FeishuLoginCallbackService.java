package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.feishu.FeishuConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.feishu.FeishuProtocolClient;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretReader;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.Assurance;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import java.net.URI;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;

/** Completes one Feishu authorization and hands a protocol-neutral assertion to the login confirmation flow. */
@Service
public class FeishuLoginCallbackService {
    static final Assurance FEISHU_ASSURANCE = new Assurance("feishu.user_access_token");

    private final FeishuLoginStartService transactions;
    private final LoginConnectionRepository connections;
    private final LoginConnectionRevisionRepository revisions;
    private final OrganizationRepository organizations;
    private final LoginConnectionSecretReader secrets;
    private final FeishuProtocolClient protocol;
    private final EnterpriseLoginConfirmationStore confirmations;
    private final EnterpriseIdentityRolloutProperties rollout;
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
        this.clock = clock;
    }

    public EnterpriseLoginConfirmationStore.Ticket prepare(String publicHandle, String state, String code,
                                                           String binding) {
        FeishuLoginStartService.Transaction transaction = transactions.consume(state, binding);
        if (!publicHandle.equals(transaction.publicHandle()) || code == null || code.isBlank()
                || !transaction.callbackUri().equals(rollout.callbackUri(publicHandle).toString())) {
            throw EnterpriseLoginConfirmationStore.unavailable();
        }
        LoginConnection connection = connections.findByPublicHandle(publicHandle)
                .filter(item -> LoginConnection.FEISHU_ADAPTER_KEY.equals(item.getAdapterKey()))
                .filter(item -> item.getId().equals(transaction.connectionId()))
                .filter(item -> item.getOrganizationId().equals(transaction.organizationId()))
                .filter(item -> item.getStatus() == LoginConnectionStatus.ACTIVE)
                .filter(item -> transaction.revisionId().equals(item.getActiveRevisionId()))
                .orElseThrow(EnterpriseLoginConfirmationStore::unavailable);
        organizations.findById(transaction.organizationId())
                .filter(org -> org.getStatus() == OrganizationStatus.ACTIVE)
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
        String accessToken = protocol.exchangeCode(configuration, secret, code, transaction.callbackUri());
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
                publicHandle, revision.getId(), transaction.returnTo(), assertion,
                accountName(user), null));
    }

    private static String accountName(FeishuProtocolClient.FeishuUser user) {
        if (user.displayName() != null && !user.displayName().isBlank()) {
            return user.displayName();
        }
        String openId = user.openId();
        return openId.length() <= 8 ? "Feishu user"
                : openId.substring(0, 4) + "…" + openId.substring(openId.length() - 4);
    }
}
