package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.feishu.FeishuConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import java.net.URI;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Resolves the active Feishu connection revision and builds the stable subject coordinate. */
@Service
public class EnterpriseFeishuConnectionService {
    private final OrganizationRepository organizations;
    private final LoginConnectionRepository connections;
    private final LoginConnectionRevisionRepository revisions;
    private final IdentityCoreActivation activation;
    private final EnterpriseIdentityRolloutProperties rollout;

    public EnterpriseFeishuConnectionService(
            OrganizationRepository organizations,
            LoginConnectionRepository connections,
            LoginConnectionRevisionRepository revisions,
            IdentityCoreActivation activation,
            EnterpriseIdentityRolloutProperties rollout
    ) {
        this.organizations = organizations;
        this.connections = connections;
        this.revisions = revisions;
        this.activation = activation;
        this.rollout = rollout;
    }

    @Transactional(readOnly = true, noRollbackFor = DomainNotFoundException.class)
    public ActiveConnection requireActive(String organizationId, String connectionId) {
        var connection = connections.findByOrganizationIdAndId(organizationId, connectionId)
                .orElseThrow(EnterpriseFeishuConnectionService::unavailable);
        return requireActive(connection, organizations.findById(organizationId));
    }

    public ExternalIdentityCoordinate coordinate(ActiveConnection connection, String subject) {
        return new ExternalIdentityCoordinate(Optional.of(connection.organizationId()), connection.connectionId(),
                URI.create("https://open.feishu.cn/apps/" + connection.configuration().appId()),
                new SubjectRef(SubjectType.FEISHU, validateSubject(subject)));
    }

    public static String validateSubject(String subject) {
        String value = subject == null ? "" : subject.strip();
        if (value.isEmpty() || value.length() > 1024
                || value.codePoints().anyMatch(codePoint -> Character.isISOControl(codePoint)
                        || Character.getType(codePoint) == Character.SURROGATE)) {
            throw new IllegalArgumentException("invalid_feishu_subject");
        }
        return value;
    }

    private ActiveConnection requireActive(LoginConnection connection, Optional<Organization> organization) {
        if (!connection.isFeishu() || connection.getStatus() != LoginConnectionStatus.ACTIVE
                || connection.getActiveRevisionId() == null
                || organization.filter(value -> value.getStatus() == OrganizationStatus.ACTIVE
                        && rollout.isOidcLoginEnabled()
                        && rollout.getOrganizationAllowlist().contains(value.getId())).isEmpty()
                || activation.modeFor(Optional.of(connection.getOrganizationId())) != IdentityCoreMode.ACTIVE) {
            throw unavailable();
        }
        var revision = revisions.findByConnectionIdAndId(connection.getId(), connection.getActiveRevisionId())
                .filter(value -> value.getFeishuConfiguration() != null)
                .orElseThrow(EnterpriseFeishuConnectionService::unavailable);
        return new ActiveConnection(connection.getOrganizationId(), connection.getId(), connection.getPublicHandle(),
                connection.getDisplayName(), revision.getId(), revision.getFeishuConfiguration());
    }

    private static DomainNotFoundException unavailable() {
        return new DomainNotFoundException("error.feishuConnection.unavailable");
    }

    public record ActiveConnection(String organizationId, String connectionId, String publicHandle,
                                   String displayName, String revisionId,
                                   FeishuConnectionConfiguration configuration) {
        @Override
        public String toString() {
            return "ActiveConnection[redacted]";
        }
    }
}
