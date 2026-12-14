package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.auth.connection.ldap.LdapConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryClient;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryIdentity;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryType;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentity;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.association.PreProvisionedLoginSubject;
import com.iflytek.skillhub.auth.federation.association.PreProvisionedLoginSubjectRepository;
import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.dto.LdapRegistrationConfirmRequest;
import com.iflytek.skillhub.dto.LdapRegistrationLookupRequest;
import com.iflytek.skillhub.dto.LdapRegistrationResponse;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.LdapRegistrationQueryRepository;
import com.iflytek.skillhub.service.EnterpriseLdapConnectionService.ActiveConnection;
import com.iflytek.skillhub.service.LdapRegistrationAttemptStore.MembershipSelection;
import com.iflytek.skillhub.service.LdapRegistrationAttemptStore.PendingRegistration;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class LdapRegistrationServiceTest {
    private static final String ORG = "org-1";
    private static final String CONNECTION = "ldap-1";
    private static final String REVISION = "rev-4";
    private static final String ACTOR = "admin-1";
    private static final String ATTEMPT = "a".repeat(43);
    private static final String LOGIN = "employee";
    private static final String EMAIL = "employee@example.test";
    private static final String SUBJECT = "51e52110-a2d9-4b2b-bb85-d9219f665791";
    private static final Instant NOW = Instant.parse("2026-11-01T10:00:00Z");
    private static final LdapConnectionConfiguration CONFIG = new LdapConnectionConfiguration("work-directory",
            "ldaps://directory.example.test", LdapDirectoryType.OPENLDAP, "dc=example,dc=test", "uid",
            "cn=reader,dc=example,dc=test");
    private static final ActiveConnection ACTIVE = new ActiveConnection(ORG, CONNECTION, REVISION, "public-handle",
            "Work directory", CONFIG, 4);
    private static final ExternalIdentityCoordinate COORDINATE = new ExternalIdentityCoordinate(Optional.of(ORG),
            CONNECTION, URI.create("urn:skillhub:ldap:work-directory"),
            new SubjectRef(new SubjectType("ldap_entry_uuid"), SUBJECT));

    private final OrganizationRepository organizations = mock(OrganizationRepository.class);
    private final OrganizationAuthorizationService authorization = mock(OrganizationAuthorizationService.class);
    private final OrganizationMembershipRepository memberships = mock(OrganizationMembershipRepository.class);
    private final UserAccountRepository accounts = mock(UserAccountRepository.class);
    private final EnterpriseLdapConnectionService ldapConnections = mock(EnterpriseLdapConnectionService.class);
    private final LoginConnectionRepository connections = mock(LoginConnectionRepository.class);
    private final LdapDirectoryClient directory = mock(LdapDirectoryClient.class);
    private final LdapRegistrationAttemptStore attempts = mock(LdapRegistrationAttemptStore.class);
    private final LdapRegistrationQueryRepository queries = mock(LdapRegistrationQueryRepository.class);
    private final PreProvisionedLoginSubjectRepository claims = mock(PreProvisionedLoginSubjectRepository.class);
    private final ExternalIdentityRepository identities = mock(ExternalIdentityRepository.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final LdapRegistrationService service = new LdapRegistrationService(organizations, authorization,
            memberships, accounts, ldapConnections, connections, directory, attempts, queries, claims, identities,
            audit, mock(RequestIdAccessor.class), Clock.fixed(NOW, ZoneOffset.UTC), transactions);

    @BeforeEach
    void prepareConnection() {
        when(ldapConnections.requireActive(ORG, CONNECTION)).thenReturn(ACTIVE);
        when(ldapConnections.secret(ACTIVE)).thenReturn("directory-fixture-secret");
        when(ldapConnections.coordinate(ACTIVE, SUBJECT)).thenReturn(COORDINATE);
        when(directory.lookup(CONFIG, "directory-fixture-secret", LOGIN))
                .thenReturn(new LdapDirectoryIdentity(SUBJECT, LOGIN, "Employee", EMAIL));
    }

    @Test
    void lookupDoesNotWriteAndConfirmationCreatesOnlyTheManualPendingMembershipAndExactClaim() {
        var pending = pending(null);
        when(attempts.save(pending)).thenReturn(ATTEMPT);
        var lookup = service.lookup(ORG, CONNECTION, ACTOR, new LdapRegistrationLookupRequest(LOGIN, null));
        assertThat(lookup.attempt()).isEqualTo(ATTEMPT);
        assertThat(lookup.loginName()).isEqualTo(LOGIN);
        assertThat(lookup.displayName()).isEqualTo("Employee");
        verifyNoInteractions(transactions, audit);
        verify(memberships, never()).save(any());
        verify(claims, never()).saveAndFlush(any());

        prepareConfirmation(pending);
        when(memberships.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        var result = confirm();

        var member = ArgumentCaptor.forClass(OrganizationMembership.class);
        var claim = ArgumentCaptor.forClass(PreProvisionedLoginSubject.class);
        var order = inOrder(directory, transactions, ldapConnections, attempts, memberships, claims);
        order.verify(attempts).save(pending);
        order.verify(directory).lookup(CONFIG, "directory-fixture-secret", LOGIN);
        order.verify(transactions).getTransaction(any());
        order.verify(ldapConnections).lockCurrent(ACTIVE);
        order.verify(attempts).consume(ATTEMPT, pending);
        order.verify(memberships).save(member.capture());
        order.verify(claims).saveAndFlush(claim.capture());
        order.verify(transactions).commit(any());
        assertThat(member.getValue().getStatus()).isEqualTo(OrganizationMembershipStatus.PROVISIONED);
        assertThat(member.getValue().getSourceType()).isEqualTo(MembershipSourceType.MANUAL);
        assertThat(member.getValue().getUserId()).isNull();
        assertThat(member.getValue().getPrimaryEmail()).isNull();
        assertThat(claim.getValue().coordinate()).isEqualTo(COORDINATE);
        assertThat(claim.getValue().isFirstLoginOnly()).isTrue();
        assertThat(result).isEqualTo(new LdapRegistrationResponse(claim.getValue().getId(),
                member.getValue().getId(), LdapRegistrationResponse.Status.PENDING));
        verify(accounts, never()).save(any());
        verify(identities, never()).saveAndFlush(any());
        verify(audit).recordOrganizationLoginConnection(eq(ACTOR), eq("LDAP_REGISTRATION_CREATED"), eq(ORG),
                eq(CONNECTION), isNull(), eq(true), contains(result.id()));
    }

    @Test
    void reusesTheSelectedAccountlessMemberOnlyWhileItsReviewedVersionIsCurrent() {
        var member = OrganizationMembership.provisioned(ORG, MembershipSourceType.DIRECTORY,
                "directory:employee", "Employee", EMAIL, NOW);
        var pending = pending(new MembershipSelection(member.getId(), member.getVersion()));
        prepareConfirmation(pending);
        when(memberships.findByOrganizationIdAndId(ORG, member.getId())).thenReturn(Optional.of(member));
        when(queries.lockPendingMembership(ORG, member.getId(), member.getVersion())).thenReturn(true, false);
        String secondAttempt = "b".repeat(43);
        when(attempts.read(secondAttempt, ORG, CONNECTION, ACTOR)).thenReturn(pending);

        assertThat(confirm().membershipId()).isEqualTo(member.getId());
        assertThatThrownBy(() -> service.confirm(ORG, CONNECTION, ACTOR, new LdapRegistrationConfirmRequest(secondAttempt)))
                .isInstanceOf(DomainConflictException.class).hasMessage("error.ldapRegistration.changed");
        verify(memberships, never()).save(any());
        verify(claims).saveAndFlush(any());
    }

    @Test
    void aReplayCannotWriteEvenIfTheDirectoryWasAlreadyCheckedByBothCallers() {
        var pending = pending(null);
        prepareConfirmation(pending);
        doThrow(LdapRegistrationAttemptStore.invalidAttempt()).when(attempts).consume(ATTEMPT, pending);

        assertThatThrownBy(this::confirm).isInstanceOf(DomainBadRequestException.class);
        verify(memberships, never()).save(any());
        verify(claims, never()).saveAndFlush(any());
        verify(transactions).rollback(any());
        verifyNoInteractions(audit);
    }

    @Test
    void rejectsAnObjectOrRevisionChangedSinceLookup() {
        var pending = pending(null);
        when(attempts.read(ATTEMPT, ORG, CONNECTION, ACTOR)).thenReturn(pending);
        when(directory.lookup(CONFIG, "directory-fixture-secret", LOGIN))
                .thenReturn(new LdapDirectoryIdentity("93591aec-9331-4ed9-b22b-9fad19501254", LOGIN, "Employee", EMAIL));

        assertThatThrownBy(this::confirm).isInstanceOf(DomainConflictException.class)
                .hasMessage("error.ldapRegistration.changed");
        when(ldapConnections.requireActive(ORG, CONNECTION)).thenReturn(new ActiveConnection(ORG, CONNECTION,
                "rev-5", "public-handle", "Work directory", CONFIG, 5));
        assertThatThrownBy(this::confirm).isInstanceOf(DomainConflictException.class)
                .hasMessage("error.ldapRegistration.changed");
        verify(directory).lookup(CONFIG, "directory-fixture-secret", LOGIN);
        verifyNoInteractions(transactions, claims, memberships, audit);
    }

    @Test
    void authentikConfirmationRequiresTheIdenticalCaseSensitiveUidAndPreservesItForRevocation() {
        var config = new LdapConnectionConfiguration("work-directory", "ldaps://directory.example.test",
                LdapDirectoryType.AUTHENTIK, "ou=users,dc=example,dc=test", "cn", "cn=reader,dc=example,dc=test");
        var active = new ActiveConnection(ORG, CONNECTION, REVISION, "public-handle", "Directory", config, 4);
        var pending = new PendingRegistration(ORG, CONNECTION, ACTOR, REVISION, 4, LOGIN, "Employee-ABC", null);
        when(ldapConnections.requireActive(ORG, CONNECTION)).thenReturn(active);
        when(ldapConnections.secret(active)).thenReturn("fixture");
        when(ldapConnections.coordinate(active, pending.subject())).thenCallRealMethod();
        when(directory.lookup(config, "fixture", LOGIN)).thenReturn(
                new LdapDirectoryIdentity("employee-abc", LOGIN, "Employee", null),
                new LdapDirectoryIdentity(pending.subject(), LOGIN, "Employee", null));
        prepareConfirmation(pending);
        assertThatThrownBy(this::confirm).isInstanceOf(DomainConflictException.class)
                .hasMessage("error.ldapRegistration.changed");
        verifyNoInteractions(transactions, claims, audit);
        when(memberships.save(any())).thenAnswer(call -> call.getArgument(0));
        var created = confirm();
        var saved = ArgumentCaptor.forClass(PreProvisionedLoginSubject.class);
        verify(claims).saveAndFlush(saved.capture());
        var registration = saved.getValue();
        assertThat(registration.coordinate().subject()).isEqualTo(
                new SubjectRef(new SubjectType("ldap_authentik_uid"), "Employee-ABC"));
        when(organizations.findByIdForWrite(ORG)).thenReturn(Optional.of(mock(Organization.class)));
        var connection = mock(LoginConnection.class);
        when(connection.getAdapterKey()).thenReturn(LoginConnection.LDAP_ADAPTER_KEY);
        when(connections.lockByOrganizationIdAndId(ORG, CONNECTION)).thenReturn(Optional.of(connection));
        when(claims.findByOrganizationIdAndId(ORG, created.id())).thenReturn(Optional.of(registration));
        service.revoke(ORG, CONNECTION, ACTOR, created.id());
        assertThat(registration.getRevokedAt()).isEqualTo(NOW);
        verify(audit).recordOrganizationLoginConnection(eq(ACTOR), eq("LDAP_REGISTRATION_REVOKED"), eq(ORG),
                eq(CONNECTION), isNull(), eq(true), contains(created.id()));
    }

    @Test
    void rechecksIdentityAdministratorAuthorityInsideTheWriteTransaction() {
        var pending = pending(null);
        prepareConfirmation(pending);
        when(authorization.requireAllowed(ORG, ACTOR, MANAGE_LOGIN_CONNECTIONS))
                .thenReturn(Set.of()).thenThrow(new DomainForbiddenException("error.organization.permission.denied"));

        assertThatThrownBy(this::confirm).isInstanceOf(DomainForbiddenException.class);
        verify(attempts, never()).consume(any(), any());
        verify(memberships, never()).save(any());
        verify(claims, never()).saveAndFlush(any());
        verifyNoInteractions(audit);
    }

    @Test
    void rejectsAnExistingPlatformAccountEvenWhenTheConflictAppearsAfterLookup() {
        prepareConfirmation(pending(null));
        when(accounts.findByEmailIgnoreCase(EMAIL)).thenReturn(Optional.of(mock(UserAccount.class)));

        assertThatThrownBy(this::confirm).isInstanceOf(DomainConflictException.class)
                .hasMessage("error.ldapRegistration.identityConflict");
        verify(memberships, never()).save(any());
        verify(claims, never()).saveAndFlush(any());
        verifyNoInteractions(audit);
    }

    @Test
    void rejectsADirectoryIdentityAlreadyBoundWithoutRelyingOnEmail() {
        when(directory.lookup(CONFIG, "directory-fixture-secret", LOGIN))
                .thenReturn(new LdapDirectoryIdentity(SUBJECT, LOGIN, "Employee", null));
        when(identities.findByCoordinate(COORDINATE)).thenReturn(Optional.of(mock(ExternalIdentity.class)));

        assertThatThrownBy(() -> service.lookup(ORG, CONNECTION, ACTOR, new LdapRegistrationLookupRequest(LOGIN, null)))
                .isInstanceOf(DomainConflictException.class).hasMessage("error.ldapRegistration.conflict");
        verifyNoInteractions(attempts, accounts, audit);
    }

    @Test
    void ambiguousDirectoryResultHasNoTicketAndCrossOrganizationMembershipNeverTriggersDirectoryLookup() {
        assertThatThrownBy(() -> service.lookup(ORG, CONNECTION, ACTOR, new LdapRegistrationLookupRequest(LOGIN, "other-org-member")))
                .isInstanceOf(DomainNotFoundException.class).hasMessage("error.ldapRegistration.memberUnavailable");
        verifyNoInteractions(directory, attempts);
        when(directory.lookup(CONFIG, "directory-fixture-secret", LOGIN))
                .thenThrow(new LdapDirectoryException(LdapDirectoryException.Reason.AMBIGUOUS_IDENTITY));

        assertThatThrownBy(() -> service.lookup(ORG, CONNECTION, ACTOR, new LdapRegistrationLookupRequest(LOGIN, null)))
                .isInstanceOf(DomainConflictException.class).hasMessage("error.ldapRegistration.ambiguous");
        verifyNoInteractions(attempts, audit);
    }

    @Test
    void revokesOnlyTheExactPendingRegistrationOnTheSelectedConnection() {
        prepareAdministrator();
        when(organizations.findByIdForWrite(ORG)).thenReturn(Optional.of(mock(Organization.class)));
        var connection = mock(LoginConnection.class);
        when(connection.getAdapterKey()).thenReturn(LoginConnection.LDAP_ADAPTER_KEY);
        when(connections.lockByOrganizationIdAndId(ORG, CONNECTION)).thenReturn(Optional.of(connection));
        var claim = PreProvisionedLoginSubject.directoryFirstLogin(ORG, "employee-member", COORDINATE, NOW);
        when(claims.findByOrganizationIdAndId(ORG, claim.getId())).thenReturn(Optional.of(claim));
        when(identities.findByCoordinate(COORDINATE)).thenReturn(Optional.of(mock(ExternalIdentity.class)), Optional.empty());

        assertThatThrownBy(() -> service.revoke(ORG, CONNECTION, ACTOR, claim.getId()))
                .isInstanceOf(DomainConflictException.class);
        assertThat(claim.isActive()).isTrue();
        service.revoke(ORG, CONNECTION, ACTOR, claim.getId());
        assertThat(claim.getRevokedAt()).isEqualTo(NOW);
        assertThatThrownBy(() -> service.revoke(ORG, CONNECTION, ACTOR, claim.getId()))
                .isInstanceOf(DomainConflictException.class);
        verify(claims).saveAndFlush(claim);
        verify(audit).recordOrganizationLoginConnection(eq(ACTOR), eq("LDAP_REGISTRATION_REVOKED"), eq(ORG),
                eq(CONNECTION), isNull(), eq(true), contains(claim.getId()));

        when(claims.findByCoordinate(COORDINATE)).thenReturn(Optional.of(claim));
        assertThatThrownBy(() -> service.lookup(ORG, CONNECTION, ACTOR, new LdapRegistrationLookupRequest(LOGIN, null)))
                .isInstanceOf(DomainConflictException.class).hasMessage("error.ldapRegistration.conflict");
        verifyNoInteractions(attempts);
    }

    private void prepareConfirmation(PendingRegistration pending) {
        prepareAdministrator();
        when(attempts.read(ATTEMPT, ORG, CONNECTION, ACTOR)).thenReturn(pending);
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(claims.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    private void prepareAdministrator() {
        var administrator = OrganizationMembership.provisioned(ORG, MembershipSourceType.MANUAL, null, "Admin", null, NOW);
        administrator.activate(ACTOR, NOW);
        when(memberships.findCurrentByOrganizationIdAndUserId(ORG, ACTOR)).thenReturn(Optional.of(administrator));
        when(memberships.lockActiveAuthorityForRead(ORG, administrator.getId(), ACTOR, administrator.getAuthorityVersion()))
                .thenReturn(true);
    }

    private static PendingRegistration pending(MembershipSelection member) {
        return new PendingRegistration(ORG, CONNECTION, ACTOR, REVISION, ACTIVE.secretVersion(), LOGIN, SUBJECT, member);
    }

    private LdapRegistrationResponse confirm() {
        return service.confirm(ORG, CONNECTION, ACTOR, new LdapRegistrationConfirmRequest(ATTEMPT));
    }
}
