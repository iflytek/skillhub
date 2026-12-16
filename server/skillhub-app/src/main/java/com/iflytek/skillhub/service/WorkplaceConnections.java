package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.oidc.EnterpriseOidcProperties;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.connection.workplace.Workplace;
import com.iflytek.skillhub.auth.connection.workplace.WorkplaceConfiguration;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.WorkplaceLoginConnectionRequest;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** Shared authority for management, pre-registration, the callback, and final confirmation. */
@Service
public class WorkplaceConnections {
    private final EnterpriseIdentityRolloutProperties rollout;
    private final EnterpriseOidcProperties management;
    private final IdentityCoreActivation core;
    private final LoginConnectionRepository connections;
    private final LoginConnectionRevisionRepository revisions;
    private final OrganizationRepository organizations;
    private final LoginConnectionProbeRepository probes;

    public WorkplaceConnections(EnterpriseIdentityRolloutProperties rollout, EnterpriseOidcProperties management,
            IdentityCoreActivation core, LoginConnectionRepository connections, LoginConnectionRevisionRepository revisions,
            OrganizationRepository organizations, LoginConnectionProbeRepository probes) {
        this.rollout = rollout;
        this.management = management;
        this.core = core;
        this.connections = connections;
        this.revisions = revisions;
        this.organizations = organizations;
        this.probes = probes;
    }

    boolean enabled(Workplace provider, String organizationId) {
        return provider != null && management.isEnabled() && rollout.allowsWorkplace(provider, organizationId)
                && core.modeFor(Optional.of(organizationId)) == IdentityCoreMode.ACTIVE;
    }

    void requireEnabled(Workplace provider, String organizationId) {
        if (!enabled(provider, organizationId) || organizations.findById(organizationId)
                .filter(org -> org.getStatus() == OrganizationStatus.ACTIVE).isEmpty()) {
            throw unavailable();
        }
    }

    String callbackForDisplay(LoginConnection connection) {
        try {
            return rollout.callbackUri(connection.getPublicHandle()).toString();
        } catch (IllegalArgumentException | IllegalStateException unconfigured) {
            // Emergency suspension remains available after a deployment removes its callback.
            return null;
        }
    }

    WorkplaceConfiguration configuration(LoginConnection connection, WorkplaceLoginConnectionRequest.Settings settings) {
        try {
            String callback = rollout.callbackUri(connection.getPublicHandle()).toString();
            return new WorkplaceConfiguration(connection.workplace(), settings.corpId(), settings.appId(), callback);
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            throw new DomainBadRequestException("error.loginConnection.workplace.invalid");
        }
    }

    WorkplaceConfiguration withCurrentCallback(LoginConnection connection, WorkplaceConfiguration previous) {
        return configuration(connection, new WorkplaceLoginConnectionRequest.Settings(previous.corpId(), previous.appId()));
    }

    void requireCurrentConfiguration(LoginConnection connection, LoginConnectionRevision revision) {
        var settings = revision.getWorkplaceConfiguration();
        if (settings == null || settings.provider() != connection.workplace()
                || !settings.callbackUri().equals(callbackForDisplay(connection)) || revision.getSecretBindingVersion() == null) {
            throw new DomainConflictException("error.loginConnection.revision.changed");
        }
    }

    LoginConnectionRevision requireTrial(LoginConnection connection, String revisionId, Instant revokedAt) {
        requireEnabled(connection.workplace(), connection.getOrganizationId());
        if (connection.getStatus() == LoginConnectionStatus.DISABLED
                || !Objects.equals(revokedAt, connection.getWorkplaceRevokedAt())) throw unavailable();
        var revision = revisions.findFirstByConnectionIdOrderByRevisionDesc(connection.getId())
                .filter(r -> revisionId.equals(r.getId())).orElseThrow(WorkplaceConnections::unavailable);
        requireCurrentConfiguration(connection, revision);
        probes.find(connection.getOrganizationId(), connection.getId(), revisionId)
                .filter(LoginConnectionProbeRepository.ProbeOutcome::succeeded).orElseThrow(WorkplaceConnections::unavailable);
        return revision;
    }

    LoginConnectionRevision active(String organizationId, String connectionId, Workplace provider) {
        var connection = connections.findByOrganizationIdAndId(organizationId, connectionId)
                .filter(item -> item.workplace() == provider).orElseThrow(WorkplaceConnections::unavailable);
        return requireActive(connection, connection.getActiveRevisionId(), connection.getWorkplaceRevokedAt());
    }

    LoginConnectionRevision requireActive(LoginConnection connection, String revisionId, Instant revokedAt) {
        requireEnabled(connection.workplace(), connection.getOrganizationId());
        if (connection.getStatus() != LoginConnectionStatus.ACTIVE || revisionId == null
                || !revisionId.equals(connection.getActiveRevisionId())
                || !Objects.equals(revokedAt, connection.getWorkplaceRevokedAt())) throw unavailable();
        var revision = revisions.findByConnectionIdAndId(connection.getId(), revisionId)
                .orElseThrow(WorkplaceConnections::unavailable);
        requireCurrentConfiguration(connection, revision);
        return revision;
    }

    private static DomainNotFoundException unavailable() {
        return new DomainNotFoundException("error.loginConnection.notFound");
    }
}
