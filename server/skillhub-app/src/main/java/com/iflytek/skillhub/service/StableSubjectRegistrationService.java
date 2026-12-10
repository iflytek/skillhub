package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.association.PreProvisionedLoginSubject;
import com.iflytek.skillhub.auth.federation.association.PreProvisionedLoginSubjectRepository;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.CasRegistrationListItem;
import com.iflytek.skillhub.dto.CasRegistrationRequest;
import com.iflytek.skillhub.dto.LdapRegistrationCandidateResponse;
import com.iflytek.skillhub.dto.LdapRegistrationResponse;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.LdapRegistrationQueryRepository;
import java.time.Clock;
import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
import java.util.function.Function;
import org.springframework.transaction.annotation.Transactional;

public abstract class StableSubjectRegistrationService {
    private static final int MAX_PAGE_SIZE = 100;

    private final OrganizationRepository organizations;
    private final OrganizationAuthorizationService authorization;
    private final OrganizationMembershipRepository memberships;
    private final LoginConnectionRepository connections;
    private final SubjectType subjectType;
    private final String messagePrefix;
    private final String auditPrefix;
    private final ExternalIdentityRepository identities;
    private final PreProvisionedLoginSubjectRepository claims;
    private final LdapRegistrationQueryRepository queries;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final Clock clock;

    protected StableSubjectRegistrationService(OrganizationRepository organizations, OrganizationAuthorizationService authorization,
            OrganizationMembershipRepository memberships, LoginConnectionRepository connections,
            SubjectType subjectType, String messagePrefix, String auditPrefix, ExternalIdentityRepository identities,
            PreProvisionedLoginSubjectRepository claims, LdapRegistrationQueryRepository queries,
            AuditLogService audit, RequestIdAccessor requestIds, Clock clock) {
        this.organizations = organizations;
        this.authorization = authorization;
        this.memberships = memberships;
        this.connections = connections;
        this.subjectType = subjectType;
        this.messagePrefix = messagePrefix;
        this.auditPrefix = auditPrefix;
        this.identities = identities;
        this.claims = claims;
        this.queries = queries;
        this.audit = audit;
        this.requestIds = requestIds;
        this.clock = clock;
    }

    @Transactional
    public LdapRegistrationResponse register(String organizationId, String connectionId, String actorId,
                                             CasRegistrationRequest input) {
        lockRegistrationAuthority(organizationId, connectionId, actorId);
        var connection = active(organizationId, connectionId);
        if (!connection.revisionId().equals(input.expectedRevisionId())) {
            throw new DomainConflictException(messagePrefix + "changed");
        }
        if ((input.membershipId() == null) == (input.displayName() == null)
                || (input.displayName() != null && input.displayName().isBlank())) {
            throw new DomainBadRequestException(messagePrefix + "memberSelection");
        }
        var coordinate = connection.coordinate().apply(input.subject());
        if (identities.findByCoordinate(coordinate).isPresent() || claims.findByCoordinate(coordinate).isPresent()) {
            throw conflict();
        }
        var now = clock.instant();
        OrganizationMembership member;
        if (input.membershipId() == null) {
            member = memberships.save(OrganizationMembership.provisioned(organizationId, MembershipSourceType.MANUAL,
                    null, input.displayName().strip(), null, now));
        } else {
            member = memberships.findByOrganizationIdAndId(organizationId, input.membershipId())
                    .filter(item -> item.getStatus() == OrganizationMembershipStatus.PROVISIONED && item.getUserId() == null)
                    .orElseThrow(() -> new DomainNotFoundException(messagePrefix + "memberUnavailable"));
            if (!queries.lockPendingMembership(organizationId, member.getId(), member.getVersion())
                    || !claims.findActiveByMembership(organizationId, member.getId()).isEmpty()) {
                throw conflict();
            }
        }
        var claim = claims.saveAndFlush(PreProvisionedLoginSubject.directoryFirstLogin(
                organizationId, member.getId(), coordinate, now));
        recordAudit(actorId, auditPrefix + "_REGISTRATION_CREATED", claim);
        return new LdapRegistrationResponse(claim.getId(), member.getId(), LdapRegistrationResponse.Status.PENDING);
    }

    @Transactional(readOnly = true)
    public PageResponse<CasRegistrationListItem> list(String organizationId, String connectionId, String actorId,
                                                       int page, int size) {
        authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        requireConnection(connections.findByOrganizationIdAndId(organizationId, connectionId).orElse(null));
        validatePage(page, size);
        if (SubjectType.SAML.equals(subjectType)) {
            return queries.listSaml(organizationId, connectionId, page, size);
        }
        if (SubjectType.CAS.equals(subjectType)) {
            return queries.listCas(organizationId, connectionId, page, size);
        }
        return queries.listBySubjectType(organizationId, connectionId, subjectType.value(), page, size);
    }

    @Transactional(readOnly = true)
    public PageResponse<LdapRegistrationCandidateResponse> candidates(
            String organizationId, String connectionId, String actorId, int page, int size) {
        authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        active(organizationId, connectionId);
        validatePage(page, size);
        return queries.candidates(organizationId, page, size);
    }

    @Transactional
    public void revoke(String organizationId, String connectionId, String actorId, String registrationId) {
        lockRegistrationAuthority(organizationId, connectionId, actorId);
        var claim = claims.findByOrganizationIdAndId(organizationId, registrationId)
                .filter(item -> connectionId.equals(item.getLoginConnectionId()) && item.isFirstLoginOnly())
                .filter(item -> subjectType.value().equals(item.getSubjectType()))
                .orElseThrow(() -> new DomainNotFoundException(messagePrefix + "notFound"));
        if (!claim.isActive() || identities.findByCoordinate(claim.coordinate()).isPresent()) {
            throw conflict();
        }
        claim.revoke(clock.instant());
        claims.saveAndFlush(claim);
        recordAudit(actorId, auditPrefix + "_REGISTRATION_REVOKED", claim);
    }

    private void lockRegistrationAuthority(String organizationId, String connectionId, String actorId) {
        organizations.findByIdForWrite(organizationId).orElseThrow(StableSubjectRegistrationService::permissionDenied);
        authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        requireConnection(connections.lockByOrganizationIdAndId(organizationId, connectionId).orElse(null));
        memberships.findCurrentByOrganizationIdAndUserId(organizationId, actorId)
                .filter(member -> memberships.lockActiveAuthorityForRead(
                        organizationId, member.getId(), actorId, member.getAuthorityVersion()))
                .orElseThrow(StableSubjectRegistrationService::permissionDenied);
    }

    private void recordAudit(String actorId, String action, PreProvisionedLoginSubject claim) {
        String revisionId = connections.findByOrganizationIdAndId(claim.getOrganizationId(), claim.getLoginConnectionId())
                .map(connection -> connection.getActiveRevisionId()).orElse(null);
        var detail = JsonNodeFactory.instance.objectNode().put("membershipId", claim.getMembershipId())
                .put("registrationId", claim.getId());
        if (revisionId != null) {
            detail.put("revisionId", revisionId);
        }
        audit.recordOrganizationLoginConnection(actorId, action, claim.getOrganizationId(), claim.getLoginConnectionId(),
                requestIds.current(), true, detail.toString());
    }

    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new DomainBadRequestException("error.pagination.invalid", MAX_PAGE_SIZE);
        }
    }

    private void requireConnection(LoginConnection connection) {
        if (connection == null || !subjectType.value().equals(connection.getAdapterKey())) {
            throw new DomainNotFoundException("error.loginConnection.notFound");
        }
    }

    private static DomainForbiddenException permissionDenied() {
        return new DomainForbiddenException("error.organization.permission.denied");
    }

    private DomainConflictException conflict() {
        return new DomainConflictException(messagePrefix + "conflict");
    }
    protected abstract ActiveRegistrationConnection active(String organizationId, String connectionId);

    protected record ActiveRegistrationConnection(String revisionId, Function<String, ExternalIdentityCoordinate> coordinate) {}
}
