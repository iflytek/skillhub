package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.iflytek.skillhub.auth.connection.gateway.GatewayAccessProperties;
import com.iflytek.skillhub.auth.connection.gateway.GatewayAssertionVerifier;
import com.iflytek.skillhub.auth.connection.gateway.GatewayConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository.ProbeOutcome;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EnterpriseGatewayConnectionService {
    private final LoginConnectionRepository connections;
    private final LoginConnectionRevisionRepository revisions;
    private final OrganizationRepository organizations;
    private final OrganizationAuthorizationService authorization;
    private final OrganizationMembershipRepository members;
    private final IdentityCoreActivation identity;
    private final GatewayAccessProperties access;
    private final LoginConnectionProbeRepository probes;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final Clock clock;

    public EnterpriseGatewayConnectionService(LoginConnectionRepository connections, LoginConnectionRevisionRepository revisions,
            OrganizationRepository organizations, OrganizationAuthorizationService authorization, OrganizationMembershipRepository members,
            IdentityCoreActivation identity, GatewayAccessProperties access, LoginConnectionProbeRepository probes,
            AuditLogService audit, RequestIdAccessor requestIds, Clock clock) {
        this.connections = connections;
        this.revisions = revisions;
        this.organizations = organizations;
        this.authorization = authorization;
        this.identity = identity;
        this.members = members;
        this.access = access;
        this.probes = probes;
        this.audit = audit;
        this.requestIds = requestIds;
        this.clock = clock;
    }

    boolean allowsOrganization(String org) {
        return access.isEnabled() && org != null && organizations.findById(org)
                .filter(o -> o.getStatus() == OrganizationStatus.ACTIVE && access.allowsOrganization(o.getSlug())).isPresent()
                && identity.modeFor(Optional.of(org)) == IdentityCoreMode.ACTIVE;
    }

    String validate(LoginConnection connection, GatewayConnectionConfiguration configuration, boolean draft) {
        if (!allowsOrganization(connection.getOrganizationId()) || configuration == null) {
            throw unavailable();
        }
        configuration.validate(clock.instant(), draft);
        access.requireApproved(configuration.loginUrl());
        return access.callbackUrl(connection.getPublicHandle());
    }

    String callback(LoginConnection connection) {
        try {
            return access.callbackUrl(connection.getPublicHandle());
        } catch (DomainBadRequestException missingDeployment) {
            return null; // Keep emergency suspension available after the deployment settings have been removed.
        }
    }

    @Transactional(readOnly = true, noRollbackFor = DomainNotFoundException.class)
    public Snapshot requireActive(String handle) {
        return snapshot(connections.findByPublicHandle(handle).orElseThrow(this::unavailable), null, null);
    }

    @Transactional(readOnly = true, noRollbackFor = DomainNotFoundException.class)
    public Snapshot requireActive(String org, String id) {
        return current(org, id, null, null);
    }

    @Transactional(readOnly = true)
    public Snapshot current(String org, String id, String trialRevision, String actor) {
        return snapshot(connections.findByOrganizationIdAndId(org, id).orElseThrow(this::unavailable), trialRevision, actor);
    }

    private Snapshot snapshot(LoginConnection row, String trialRevision, String actor) {
        if (!row.isGateway() || row.getStatus() == LoginConnectionStatus.DISABLED) {
            throw unavailable();
        }
        boolean trial = trialRevision != null;
        if (trial) {
            authorization.requireAllowed(row.getOrganizationId(), actor, MANAGE_LOGIN_CONNECTIONS);
        } else if (row.getStatus() != LoginConnectionStatus.ACTIVE || row.getActiveRevisionId() == null) {
            throw unavailable();
        }
        var revision = (trial ? revisions.findFirstByConnectionIdOrderByRevisionDesc(row.getId())
                : revisions.findByConnectionIdAndId(row.getId(), row.getActiveRevisionId())).orElseThrow(this::unavailable);
        if (trial && !revision.getId().equals(trialRevision)) {
            throw new DomainConflictException("error.loginConnection.revision.changed");
        }
        var config = revision.getGatewayConfiguration();
        try {
            String callback = validate(row, config, trial);
            return new Snapshot(row.getOrganizationId(), row.getId(), revision.getId(), row.getPublicHandle(),
                    row.getDisplayName(), config, row.getGatewayRevokedAt(), callback);
        } catch (DomainBadRequestException invalid) {
            throw unavailable();
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockCurrent(Snapshot expected) {
        if (!snapshot(lock(expected), null, null).equals(expected)) {
            throw unavailable();
        }
    }

    private LoginConnection lock(Snapshot target) {
        organizations.findByIdForWrite(target.organizationId()).orElseThrow(this::unavailable);
        return connections.lockByOrganizationIdAndId(target.organizationId(), target.connectionId()).orElseThrow(this::unavailable);
    }

    public ExternalIdentityCoordinate coordinate(Snapshot target, String subject) {
        return new ExternalIdentityCoordinate(Optional.of(target.organizationId()), target.connectionId(),
                URI.create(target.configuration().issuer()), GatewayAssertionVerifier.subject(subject));
    }

    @Transactional
    public void recordTrial(Snapshot expected, String actor, String summary, Instant deadline) {
        var row = lock(expected);
        String org = expected.organizationId();
        members.findCurrentByOrganizationIdAndUserId(org, actor)
                .filter(m -> members.lockActiveAuthorityForRead(org, m.getId(), actor, m.getAuthorityVersion()))
                .orElseThrow(() -> new DomainForbiddenException("error.organization.permission.denied"));
        if (!snapshot(row, expected.revisionId(), actor).equals(expected) || !clock.instant().isBefore(deadline)) {
            throw unavailable();
        }
        var now = clock.instant();
        row.recordSuccessfulTest(expected.revisionId(), now);
        String request = requestIds.current();
        probes.record(org, row.getId(), expected.revisionId(), request, now,
                new ProbeOutcome("SUCCEEDED", null, now, summary, request));
        var detail = JsonNodeFactory.instance.objectNode().put("revisionId", expected.revisionId());
        audit.recordOrganizationLoginConnection(actor, "GATEWAY_TRIAL_COMPLETED", org, row.getId(), request, true, detail.toString());
    }

    private DomainNotFoundException unavailable() {
        return new DomainNotFoundException("error.auth.enterprise.gatewayUnavailable");
    }

    public record Snapshot(String organizationId, String connectionId, String revisionId, String publicHandle,
            String displayName, GatewayConnectionConfiguration configuration, Instant revokedAt, String callback) {}
}
