package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.iflytek.skillhub.auth.connection.oidc.EnterpriseOidcProperties;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.association.PreProvisionedLoginSubject;
import com.iflytek.skillhub.auth.federation.association.PreProvisionedLoginSubjectRepository;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.config.DirectoryProvisioningProperties;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.OidcPreauthorizationCandidateResponse;
import com.iflytek.skillhub.dto.OidcPreauthorizationRequest;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.OidcPreauthorizationQueryRepository;
import java.net.URI;
import java.time.Clock;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OidcPreauthorizationService {
    private static final int MAX_PAGE_SIZE = 100;
    private final OrganizationRepository organizations;
    private final OrganizationAuthorizationService authorization;
    private final OrganizationMembershipRepository memberships;
    private final DirectoryProvisioningProperties directory;
    private final EnterpriseOidcProperties oidc;
    private final EnterpriseIdentityRolloutProperties rollout;
    private final IdentityCoreActivation core;
    private final OidcPreauthorizationQueryRepository candidates;
    private final LoginConnectionRepository connections;
    private final LoginConnectionRevisionRepository revisions;
    private final PreProvisionedLoginSubjectRepository claims;
    private final ExternalIdentityRepository identities;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final Clock clock;

    public OidcPreauthorizationService(OrganizationRepository organizations, OrganizationAuthorizationService authorization,
            OrganizationMembershipRepository memberships,
            DirectoryProvisioningProperties directory, EnterpriseOidcProperties oidc, EnterpriseIdentityRolloutProperties rollout,
            IdentityCoreActivation core, OidcPreauthorizationQueryRepository candidates, LoginConnectionRepository connections,
            LoginConnectionRevisionRepository revisions, PreProvisionedLoginSubjectRepository claims,
            ExternalIdentityRepository identities, AuditLogService audit, RequestIdAccessor requestIds, Clock clock) {
        this.organizations = organizations;
        this.authorization = authorization;
        this.memberships = memberships;
        this.directory = directory;
        this.oidc = oidc;
        this.rollout = rollout;
        this.core = core;
        this.candidates = candidates;
        this.connections = connections;
        this.revisions = revisions;
        this.claims = claims;
        this.identities = identities;
        this.audit = audit;
        this.requestIds = requestIds;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PageResponse<OidcPreauthorizationCandidateResponse> candidates(String organizationId, String actorId,
            int page, int size) {
        authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new DomainBadRequestException("error.pagination.invalid", MAX_PAGE_SIZE);
        }
        return candidates.candidates(organizationId, registrationEnabled(organizationId), page, size);
    }

    @Transactional
    public OidcPreauthorizationCandidateResponse create(String organizationId, String actorId,
            OidcPreauthorizationRequest request) {
        lockAuthority(organizationId, actorId);
        if (!registrationEnabled(organizationId)) {
            throw new DomainNotFoundException("error.oidcPreauthorization.disabled");
        }
        var coordinate = activeCoordinate(organizationId, request);
        var member = candidates.lockCandidate(organizationId, request.membershipId())
                .orElseThrow(() -> new DomainNotFoundException("error.oidcPreauthorization.memberUnavailable"));
        if (identities.findByCoordinate(coordinate).isPresent()) {
            throw conflict();
        }
        var existing = claims.findByCoordinate(coordinate);
        if (existing.isPresent()) {
            var claim = existing.orElseThrow();
            if (claim.isFirstLoginOnly() && claim.isActive() && claim.getId().equals(member.claimId())) {
                return member;
            }
            throw conflict();
        }
        if (member.claimId() != null) {
            throw conflict();
        }
        var claim = claims.saveAndFlush(PreProvisionedLoginSubject.directoryFirstLogin(
                organizationId, member.membershipId(), coordinate, clock.instant()));
        recordAudit(actorId, "OIDC_PREAUTHORIZATION_CREATED", claim);
        return new OidcPreauthorizationCandidateResponse(member.membershipId(), member.displayName(), member.userName(),
                claim.getId(), claim.getLoginConnectionId(), member.loginConnectionName());
    }

    @Transactional
    public void revoke(String organizationId, String actorId, String claimId) {
        lockAuthority(organizationId, actorId);
        var claim = claims.findByOrganizationIdAndId(organizationId, claimId)
                .filter(PreProvisionedLoginSubject::isFirstLoginOnly)
                .filter(item -> SubjectType.OIDC.value().equals(item.getSubjectType()))
                .filter(item -> candidates.isScimMember(organizationId, item.getMembershipId()))
                .orElseThrow(() -> new DomainNotFoundException("error.oidcPreauthorization.notFound"));
        if (claim.isConsumed() || identities.findByCoordinate(claim.coordinate()).isPresent()) {
            throw conflict();
        }
        if (claim.isActive()) {
            claim.revoke(clock.instant());
            claims.saveAndFlush(claim);
            recordAudit(actorId, "OIDC_PREAUTHORIZATION_REVOKED", claim);
        }
    }

    private ExternalIdentityCoordinate activeCoordinate(String organizationId, OidcPreauthorizationRequest request) {
        String connectionId = request.loginConnectionId();
        var connection = connections.lockByOrganizationIdAndId(organizationId, connectionId)
                .filter(item -> LoginConnection.OIDC_ADAPTER_KEY.equals(item.getAdapterKey()))
                .orElseThrow(() -> new DomainNotFoundException("error.loginConnection.notFound"));
        if (connection.getStatus() != LoginConnectionStatus.ACTIVE || connection.getActiveRevisionId() == null) {
            throw new DomainConflictException("error.oidcPreauthorization.connectionInactive");
        }
        if (!connection.getActiveRevisionId().equals(request.expectedActiveRevisionId())) {
            throw new DomainConflictException("error.oidcPreauthorization.revisionChanged");
        }
        var revision = revisions.findByConnectionIdAndId(connectionId, connection.getActiveRevisionId())
                .orElseThrow(() -> new DomainConflictException("error.oidcPreauthorization.connectionInactive"));
        return new ExternalIdentityCoordinate(Optional.of(organizationId), connectionId,
                URI.create(revision.getConfiguration().issuer()), new SubjectRef(SubjectType.OIDC, request.subject()));
    }

    private void lockAuthority(String organizationId, String actorId) {
        // Callback confirmation holds a shared lock here. Role and connection writers also lock the organization first.
        organizations.findByIdForWrite(organizationId)
                .orElseThrow(() -> new DomainForbiddenException("error.organization.permission.denied"));
        authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        // SCIM can suspend an identity administrator without taking the organization lock.
        memberships.findCurrentByOrganizationIdAndUserId(organizationId, actorId)
                .filter(member -> memberships.lockActiveAuthorityForRead(
                        organizationId, member.getId(), actorId, member.getAuthorityVersion()))
                .orElseThrow(() -> new DomainForbiddenException("error.organization.permission.denied"));
    }

    boolean registrationEnabled(String organizationId) {
        return directory.allows(organizationId) && oidc.isEnabled() && rollout.isOidcLoginEnabled()
                && core.modeFor(Optional.of(organizationId)) == IdentityCoreMode.ACTIVE;
    }

    private void recordAudit(String actorId, String action, PreProvisionedLoginSubject claim) {
        var detail = JsonNodeFactory.instance.objectNode().put("membershipId", claim.getMembershipId())
                .put("claimId", claim.getId());
        audit.recordOrganizationLoginConnection(actorId, action, claim.getOrganizationId(), claim.getLoginConnectionId(),
                requestIds.current(), true, detail.toString());
    }

    private static DomainConflictException conflict() {
        return new DomainConflictException("error.oidcPreauthorization.conflict");
    }
}
