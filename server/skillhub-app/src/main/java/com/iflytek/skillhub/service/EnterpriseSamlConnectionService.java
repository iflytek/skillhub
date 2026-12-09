package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.connection.saml.SamlAccessProperties;
import com.iflytek.skillhub.auth.connection.saml.SamlConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.saml.SamlProtocolException;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretReader;
import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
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
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EnterpriseSamlConnectionService {
    private final LoginConnectionRepository connections;
    private final LoginConnectionRevisionRepository revisions;
    private final OrganizationRepository organizations;
    private final OrganizationAuthorizationService authorization;
    private final OrganizationMembershipRepository memberships;
    private final IdentityCoreActivation identity;
    private final SamlAccessProperties settings;
    private final EnterpriseSamlTrust trust;
    private final LoginConnectionSecretReader secrets;
    private final LoginConnectionProbeRepository probes;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final ObjectMapper mapper;
    private final Clock clock;

    public EnterpriseSamlConnectionService(LoginConnectionRepository connections, LoginConnectionRevisionRepository revisions,
            OrganizationRepository organizations, OrganizationAuthorizationService authorization, OrganizationMembershipRepository memberships,
            IdentityCoreActivation identity,
            SamlAccessProperties settings, EnterpriseSamlTrust trust, LoginConnectionSecretReader secrets,
            LoginConnectionProbeRepository probes, AuditLogService audit, RequestIdAccessor requestIds, ObjectMapper mapper, Clock clock) {
        this.connections = connections;
        this.revisions = revisions;
        this.organizations = organizations;
        this.authorization = authorization;
        this.identity = identity;
        this.memberships = memberships;
        this.settings = settings;
        this.trust = trust;
        this.secrets = secrets;
        this.probes = probes;
        this.audit = audit;
        this.requestIds = requestIds;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional(readOnly = true, noRollbackFor = DomainNotFoundException.class)
    public ActiveConnection requireActive(String handle) {
        return active(connections.findByPublicHandle(handle).filter(LoginConnection::isSaml).orElseThrow(this::unavailable));
    }

    @Transactional(readOnly = true, noRollbackFor = DomainNotFoundException.class)
    public ActiveConnection requireActive(String org, String id) {
        return active(connections.findByOrganizationIdAndId(org, id).filter(LoginConnection::isSaml).orElseThrow(this::unavailable));
    }

    private ActiveConnection active(LoginConnection connection) {
        if (connection.getStatus() != LoginConnectionStatus.ACTIVE || connection.getActiveRevisionId() == null) {
            throw unavailable();
        }
        var revision = revision(connection.getId(), connection.getActiveRevisionId());
        try {
            return snapshot(connection, revision, false);
        } catch (DomainBadRequestException | SamlProtocolException invalid) {
            throw unavailable();
        }
    }

    @Transactional(readOnly = true)
    public ActiveConnection requireTrial(String org, String id, String revisionId, String actorId) {
        authorization.requireAllowed(org, actorId, MANAGE_LOGIN_CONNECTIONS);
        return trial(connections.findByOrganizationIdAndId(org, id).filter(LoginConnection::isSaml).orElseThrow(this::unavailable), revisionId);
    }

    private ActiveConnection trial(LoginConnection connection, String revisionId) {
        if (connection.getStatus() == LoginConnectionStatus.DISABLED) {
            throw unavailable();
        }
        var latest = revisions.findFirstByConnectionIdOrderByRevisionDesc(connection.getId()).orElseThrow(this::unavailable);
        if (!latest.getId().equals(revisionId)) {
            throw new DomainConflictException("error.loginConnection.revision.changed");
        }
        return snapshot(connection, latest, true);
    }

    private ActiveConnection snapshot(LoginConnection connection, LoginConnectionRevision revision, boolean strict) {
        String org = connection.getOrganizationId();
        if (!allowsOrganization(org)) {
            throw unavailable();
        }
        var config = trust.usable(connection, revision.getSamlConfiguration(), strict);
        String handle = connection.getPublicHandle();
        return new ActiveConnection(org, connection.getId(), revision.getId(), handle, connection.getDisplayName(),
                config, connection.getSamlRevokedAt(), settings.spEntityId(handle), settings.acsUrl(handle));
    }

    boolean allowsOrganization(String org) {
        return org != null && organizations.findById(org).filter(value -> value.getStatus() == OrganizationStatus.ACTIVE
                && settings.allowsOrganization(value.getSlug())).isPresent()
                && identity.modeFor(Optional.of(org)) == IdentityCoreMode.ACTIVE;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockCurrent(ActiveConnection expected) {
        if (!active(locked(expected)).equals(expected)) {
            throw unavailable();
        }
    }

    private LoginConnection locked(ActiveConnection expected) {
        organizations.findByIdForWrite(expected.organizationId()).orElseThrow(this::unavailable);
        return connections.lockByOrganizationIdAndId(expected.organizationId(), expected.connectionId())
                .filter(LoginConnection::isSaml).orElseThrow(this::unavailable);
    }

    @Transactional
    public String signingKey(ActiveConnection expected) {
        var connection = locked(expected);
        boolean active = connection.getStatus() == LoginConnectionStatus.ACTIVE
                && expected.revisionId().equals(connection.getActiveRevisionId());
        ActiveConnection current = active ? active(connection) : trial(connection, expected.revisionId());
        if (!expected.equals(current)) {
            throw unavailable();
        }
        var revision = revision(expected.connectionId(), expected.revisionId());
        try {
            return signingKey(connection, revision);
        } catch (DomainConflictException missing) {
            throw unavailable();
        }
    }

    String signingKey(LoginConnection connection, LoginConnectionRevision revision) {
        try {
            return secrets.readSaml(connection.getOrganizationId(), connection.getId(), revision.getSecretBindingVersion())
                    .orElseThrow(() -> new DomainConflictException("error.loginConnection.secret.unavailable"));
        } catch (IllegalStateException missingEnvelopeKey) {
            throw new DomainConflictException("error.loginConnection.secret.unavailable");
        }
    }

    public ExternalIdentityCoordinate coordinate(ActiveConnection snapshot, String subject) {
        return new ExternalIdentityCoordinate(Optional.of(snapshot.organizationId()), snapshot.connectionId(),
                URI.create(snapshot.configuration().issuer()), new SubjectRef(SubjectType.SAML, subject));
    }

    @Transactional
    public void recordSuccessfulTrial(ActiveConnection expected, String actorId, String maskedSubject) {
        Objects.requireNonNull(maskedSubject);
        if (maskedSubject.length() > 64 || maskedSubject.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid masked preview");
        }
        var connection = locked(expected);
        // Directory revocation can update the member without writing the organization row.
        memberships.findCurrentByOrganizationIdAndUserId(expected.organizationId(), actorId)
                .filter(member -> memberships.lockActiveAuthorityForRead(expected.organizationId(), member.getId(), actorId,
                        member.getAuthorityVersion()))
                .orElseThrow(() -> new DomainForbiddenException("error.organization.permission.denied"));
        authorization.requireAllowed(expected.organizationId(), actorId, MANAGE_LOGIN_CONNECTIONS);
        if (!trial(connection, expected.revisionId()).equals(expected)) {
            throw new DomainConflictException("error.loginConnection.revision.changed");
        }
        var now = clock.instant();
        connection.recordSuccessfulTest(expected.revisionId(), now);
        String request = requestIds.current();
        probes.record(expected.organizationId(), expected.connectionId(), expected.revisionId(), request, now,
                new ProbeOutcome("SUCCEEDED", null, now, maskedSubject, request));
        var detail = mapper.createObjectNode().put("revisionId", expected.revisionId()).put("result", "SUCCEEDED");
        audit.recordOrganizationLoginConnection(actorId, "SAML_TRIAL_COMPLETED", expected.organizationId(),
                expected.connectionId(), request, true, detail.toString());
    }

    private LoginConnectionRevision revision(String id, String revisionId) {
        return revisions.findByConnectionIdAndId(id, revisionId).orElseThrow(this::unavailable);
    }

    private DomainNotFoundException unavailable() {
        return new DomainNotFoundException("error.auth.enterprise.samlUnavailable");
    }

    public record ActiveConnection(String organizationId, String connectionId, String revisionId, String publicHandle,
            String displayName, SamlConnectionConfiguration configuration, Instant revokedAt, String spEntityId, String acsUrl) { }
}
