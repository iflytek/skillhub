package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryClient;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryIdentity;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryType;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.association.PreProvisionedLoginSubject;
import com.iflytek.skillhub.auth.federation.association.PreProvisionedLoginSubjectRepository;
import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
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
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.dto.LdapRegistrationCandidateResponse;
import com.iflytek.skillhub.dto.LdapRegistrationConfirmRequest;
import com.iflytek.skillhub.dto.LdapRegistrationListItem;
import com.iflytek.skillhub.dto.LdapRegistrationLookupRequest;
import com.iflytek.skillhub.dto.LdapRegistrationLookupResponse;
import com.iflytek.skillhub.dto.LdapRegistrationResponse;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.LdapRegistrationQueryRepository;
import com.iflytek.skillhub.service.EnterpriseLdapConnectionService.ActiveConnection;
import com.iflytek.skillhub.service.LdapRegistrationAttemptStore.MembershipSelection;
import com.iflytek.skillhub.service.LdapRegistrationAttemptStore.PendingRegistration;
import java.time.Clock;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class LdapRegistrationService {
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_DISPLAY_NAME_LENGTH = 128;

    private final OrganizationRepository organizations;
    private final OrganizationAuthorizationService authorization;
    private final OrganizationMembershipRepository memberships;
    private final UserAccountRepository accounts;
    private final EnterpriseLdapConnectionService ldapConnections;
    private final LoginConnectionRepository connections;
    private final LdapDirectoryClient directory;
    private final LdapRegistrationAttemptStore attempts;
    private final LdapRegistrationQueryRepository queries;
    private final PreProvisionedLoginSubjectRepository claims;
    private final ExternalIdentityRepository identities;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final Clock clock;
    private final TransactionTemplate transactions;

    public LdapRegistrationService(OrganizationRepository organizations, OrganizationAuthorizationService authorization,
            OrganizationMembershipRepository memberships, UserAccountRepository accounts,
            EnterpriseLdapConnectionService ldapConnections, LoginConnectionRepository connections,
            LdapDirectoryClient directory, LdapRegistrationAttemptStore attempts, LdapRegistrationQueryRepository queries,
            PreProvisionedLoginSubjectRepository claims, ExternalIdentityRepository identities,
            AuditLogService audit, RequestIdAccessor requestIds, Clock clock, PlatformTransactionManager transactionManager) {
        this.organizations = organizations;
        this.authorization = authorization;
        this.memberships = memberships;
        this.accounts = accounts;
        this.ldapConnections = ldapConnections;
        this.connections = connections;
        this.directory = directory;
        this.attempts = attempts;
        this.queries = queries;
        this.claims = claims;
        this.identities = identities;
        this.audit = audit;
        this.requestIds = requestIds;
        this.clock = clock;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public LdapRegistrationLookupResponse lookup(String organizationId, String connectionId, String actorId,
            LdapRegistrationLookupRequest input) {
        authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        var connection = ldapConnections.requireActive(organizationId, connectionId);
        var member = input.membershipId() == null ? null : pendingMembership(organizationId, input.membershipId());
        var identity = lookupDirectory(connection, input.username());
        requireUnregistered(ldapConnections.coordinate(connection, identity.subject()), identity.email(), member);
        var selection = member == null ? null : new MembershipSelection(member.getId(), member.getVersion());
        String attempt = attempts.save(new PendingRegistration(organizationId, connectionId, actorId,
                connection.revisionId(), connection.secretVersion(), input.username(), identity.subject(), selection));
        return new LdapRegistrationLookupResponse(attempt, identity.loginName(), displayName(identity));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public LdapRegistrationResponse confirm(String organizationId, String connectionId, String actorId,
            LdapRegistrationConfirmRequest input) {
        authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        var pending = attempts.read(input.attempt(), organizationId, connectionId, actorId);
        var connection = ldapConnections.requireActive(organizationId, connectionId);
        if (!pending.revisionId().equals(connection.revisionId()) || pending.secretVersion() != connection.secretVersion()) {
            throw changed();
        }
        var identity = lookupDirectory(connection, pending.username());
        if (!pending.subject().equals(identity.subject())) {
            throw changed();
        }
        return transactions.execute(status -> createRegistration(connection, actorId, input.attempt(), pending, identity));
    }

    private LdapRegistrationResponse createRegistration(ActiveConnection connection, String actorId, String attempt,
            PendingRegistration pending, LdapDirectoryIdentity identity) {
        String organizationId = connection.organizationId();
        ldapConnections.lockCurrent(connection);
        authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        lockActorAuthority(organizationId, actorId);
        // Redis invalidation is atomic. It must succeed before any SQL writes and is never undone on SQL rollback.
        attempts.consume(attempt, pending);
        OrganizationMembership member = null;
        if (pending.membership() != null) {
            var selection = pending.membership();
            if (!queries.lockPendingMembership(organizationId, selection.id(), selection.version())) {
                throw changed();
            }
            member = pendingMembership(organizationId, selection.id());
        }
        var coordinate = ldapConnections.coordinate(connection, identity.subject());
        requireUnregistered(coordinate, identity.email(), member);
        var now = clock.instant();
        if (member == null) {
            // Unverified directory mail must not become a verified-email correlation credential.
            member = memberships.save(OrganizationMembership.provisioned(organizationId, MembershipSourceType.MANUAL,
                    null, displayName(identity), null, now));
        }
        var claim = claims.saveAndFlush(PreProvisionedLoginSubject.directoryFirstLogin(
                organizationId, member.getId(), coordinate, now));
        recordAudit(actorId, "LDAP_REGISTRATION_CREATED", claim);
        return new LdapRegistrationResponse(claim.getId(), claim.getMembershipId(), LdapRegistrationResponse.Status.PENDING);
    }

    @Transactional(readOnly = true)
    public PageResponse<LdapRegistrationListItem> list(String organizationId, String connectionId, String actorId,
            int page, int size) {
        authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        requireLdapConnection(connections.findByOrganizationIdAndId(organizationId, connectionId).orElse(null));
        validatePage(page, size);
        return queries.list(organizationId, connectionId, page, size);
    }

    @Transactional(readOnly = true)
    public PageResponse<LdapRegistrationCandidateResponse> candidates(String organizationId, String connectionId,
            String actorId, int page, int size) {
        authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        ldapConnections.requireActive(organizationId, connectionId);
        validatePage(page, size);
        return queries.candidates(organizationId, page, size);
    }

    @Transactional
    public void revoke(String organizationId, String connectionId, String actorId, String registrationId) {
        organizations.findByIdForWrite(organizationId).orElseThrow(LdapRegistrationService::permissionDenied);
        authorization.requireAllowed(organizationId, actorId, MANAGE_LOGIN_CONNECTIONS);
        requireLdapConnection(connections.lockByOrganizationIdAndId(organizationId, connectionId).orElse(null));
        lockActorAuthority(organizationId, actorId);
        var claim = claims.findByOrganizationIdAndId(organizationId, registrationId)
                .filter(item -> connectionId.equals(item.getLoginConnectionId()) && item.isFirstLoginOnly())
                .filter(item -> LdapDirectoryType.SUBJECT_TYPES.contains(item.getSubjectType()))
                .orElseThrow(() -> new DomainNotFoundException("error.ldapRegistration.notFound"));
        // The organization and connection locks also serialize first-login claim consumption.
        if (!claim.isActive() || identities.findByCoordinate(claim.coordinate()).isPresent()) {
            throw conflict();
        }
        claim.revoke(clock.instant());
        claims.saveAndFlush(claim);
        recordAudit(actorId, "LDAP_REGISTRATION_REVOKED", claim);
    }

    private void lockActorAuthority(String organizationId, String actorId) {
        // Directory membership updates can occur independently of the organization lock.
        memberships.findCurrentByOrganizationIdAndUserId(organizationId, actorId)
                .filter(member -> memberships.lockActiveAuthorityForRead(
                        organizationId, member.getId(), actorId, member.getAuthorityVersion()))
                .orElseThrow(LdapRegistrationService::permissionDenied);
    }

    private OrganizationMembership pendingMembership(String organizationId, String membershipId) {
        return memberships.findByOrganizationIdAndId(organizationId, membershipId)
                .filter(member -> member.getStatus() == OrganizationMembershipStatus.PROVISIONED && member.getUserId() == null)
                .orElseThrow(() -> new DomainNotFoundException("error.ldapRegistration.memberUnavailable"));
    }

    private void requireUnregistered(ExternalIdentityCoordinate coordinate, String email, OrganizationMembership member) {
        String organizationId = coordinate.organizationId().orElseThrow();
        if (identities.findByCoordinate(coordinate).isPresent() || claims.findByCoordinate(coordinate).isPresent()
                || (member != null && !claims.findActiveByMembership(organizationId, member.getId()).isEmpty())) {
            throw conflict();
        }
        if (email != null && (accounts.findByEmailIgnoreCase(email).isPresent()
                || memberships.findIdentityCorrelationCandidatesByPrimaryEmail(organizationId, email).stream()
                        .anyMatch(candidate -> member == null || !candidate.getId().equals(member.getId())))) {
            throw new DomainConflictException("error.ldapRegistration.identityConflict");
        }
        if (member != null && member.getPrimaryEmail() != null
                && (email == null || !email.equalsIgnoreCase(member.getPrimaryEmail()))
                && accounts.findByEmailIgnoreCase(member.getPrimaryEmail()).isPresent()) {
            throw new DomainConflictException("error.ldapRegistration.identityConflict");
        }
    }

    private LdapDirectoryIdentity lookupDirectory(ActiveConnection connection, String username) {
        try {
            return directory.lookup(connection.configuration(), ldapConnections.secret(connection), username);
        } catch (LdapDirectoryException failure) {
            throw switch (failure.reason()) {
                case INVALID_CREDENTIALS -> new DomainNotFoundException("error.ldapRegistration.noMatch");
                case AMBIGUOUS_IDENTITY -> new DomainConflictException("error.ldapRegistration.ambiguous");
                case INVALID_CONFIGURATION, UNAVAILABLE ->
                        new AuthFlowException(HttpStatus.SERVICE_UNAVAILABLE, "error.ldapRegistration.unavailable");
            };
        }
    }

    private void recordAudit(String actorId, String action, PreProvisionedLoginSubject claim) {
        var detail = JsonNodeFactory.instance.objectNode().put("membershipId", claim.getMembershipId())
                .put("registrationId", claim.getId());
        if (claim.getBatchId() != null) {
            detail.put("batchId", claim.getBatchId()).put("generation", claim.getAdmissionGeneration());
        }
        audit.recordOrganizationLoginConnection(actorId, action, claim.getOrganizationId(), claim.getLoginConnectionId(),
                requestIds.current(), true, detail.toString());
    }

    private static String displayName(LdapDirectoryIdentity identity) {
        String value = identity.displayName() == null ? identity.loginName() : identity.displayName();
        if (value.length() <= MAX_DISPLAY_NAME_LENGTH) {
            return value;
        }
        int end = Character.isHighSurrogate(value.charAt(MAX_DISPLAY_NAME_LENGTH - 1))
                ? MAX_DISPLAY_NAME_LENGTH - 1 : MAX_DISPLAY_NAME_LENGTH;
        return value.substring(0, end);
    }

    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new DomainBadRequestException("error.pagination.invalid", MAX_PAGE_SIZE);
        }
    }

    private static void requireLdapConnection(LoginConnection connection) {
        if (connection == null || !LoginConnection.LDAP_ADAPTER_KEY.equals(connection.getAdapterKey())) {
            throw new DomainNotFoundException("error.loginConnection.notFound");
        }
    }

    private static DomainForbiddenException permissionDenied() {
        return new DomainForbiddenException("error.organization.permission.denied");
    }

    private static DomainConflictException conflict() {
        return new DomainConflictException("error.ldapRegistration.conflict");
    }

    private static DomainConflictException changed() {
        return new DomainConflictException("error.ldapRegistration.changed");
    }
}
