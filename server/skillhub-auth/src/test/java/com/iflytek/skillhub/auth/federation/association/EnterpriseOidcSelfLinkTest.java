package com.iflytek.skillhub.auth.federation.association;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.auth.federation.core.EnterpriseIdentitySecurityEventRecorder;
import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.federation.core.IdentityCorrelationPolicySettings;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.auth.federation.core.VerifiedEmail;
import com.iflytek.skillhub.domain.event.NamespaceEnrollmentIdentityEvent;
import com.iflytek.skillhub.domain.namespace.GlobalNamespaceMembershipService;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.OrganizationDomainRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.domain.user.UserStatus;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class EnterpriseOidcSelfLinkTest {

    private static final String ORGANIZATION = "org-1";
    private static final String CONNECTION = "connection-1";
    private static final String ACTOR = "user-1";
    private static final Instant NOW = Instant.parse("2026-11-30T10:30:00Z");
    private static final Instant PROOF_EXPIRY = NOW.plusSeconds(30);

    private final IdentityCoreActivation activation = mock(IdentityCoreActivation.class);
    private final ExternalIdentityRepository bindings = mock(ExternalIdentityRepository.class);
    private final PreProvisionedLoginSubjectRepository claims = mock(PreProvisionedLoginSubjectRepository.class);
    private final OrganizationMembershipRepository memberships = mock(OrganizationMembershipRepository.class);
    private final UserAccountRepository accounts = mock(UserAccountRepository.class);
    private final GlobalNamespaceMembershipService namespace = mock(GlobalNamespaceMembershipService.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final Runnable authority = mock(Runnable.class);
    private final UserAccount account = new UserAccount(ACTOR, "Employee", null, null);
    private final OrganizationMembership membership = OrganizationMembership.invited(
            ORGANIZATION, "fixture-invitation", "Employee", null, NOW);
    private final IdentityAssertion assertion = assertion(SubjectType.OIDC);
    private final ExternalIdentityCoordinate coordinate = ExternalIdentityCoordinate.from(assertion);

    private final EnterpriseIdentityAssociationService service = new EnterpriseIdentityAssociationService(
            activation, bindings, claims, mock(OrganizationDomainRepository.class), memberships,
            mock(OrganizationRepository.class), accounts, namespace, events, transactions,
            Clock.fixed(NOW, ZoneOffset.UTC), mock(EnterpriseIdentitySecurityEventRecorder.class));

    @BeforeEach
    void prepareVerifiedActor() {
        membership.activate(ACTOR, NOW);
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(activation.modeFor(Optional.of(ORGANIZATION))).thenReturn(IdentityCoreMode.ACTIVE);
        when(accounts.findLockedFreshById(ACTOR)).thenReturn(Optional.of(account));
        when(memberships.lockActiveAuthorityForRead(
                ORGANIZATION, membership.getId(), ACTOR, membership.getAuthorityVersion())).thenReturn(true);
    }

    @Test
    void linksOnlyTheCurrentActorAndPublishesOneAuditEventInTheTransaction() {
        when(bindings.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));

        link();

        var binding = ArgumentCaptor.forClass(ExternalIdentity.class);
        var order = inOrder(authority, accounts, memberships, bindings, events, transactions);
        order.verify(authority).run();
        order.verify(accounts).findLockedFreshById(ACTOR);
        order.verify(memberships).lockActiveAuthorityForRead(
                ORGANIZATION, membership.getId(), ACTOR, membership.getAuthorityVersion());
        order.verify(bindings).saveAndFlush(binding.capture());
        assertThat(binding.getValue().getUserId()).isEqualTo(ACTOR);
        assertThat(binding.getValue().coordinate()).isEqualTo(coordinate);
        order.verify(events).publishEvent(new NamespaceEnrollmentIdentityEvent.EnterpriseBinding(
                ACTOR, ORGANIZATION, membership.getId(), binding.getValue().getId(), false));
        order.verify(events).publishEvent(new OrganizationOidcIdentityLinkedEvent(
                ACTOR, ORGANIZATION, CONNECTION, binding.getValue().getId()));
        order.verify(transactions).commit(any());
        verify(accounts, never()).save(any());
        verify(memberships, never()).save(any());
        verifyNoInteractions(namespace);
    }

    @Test
    void exactActiveBindingIsIdempotent() {
        when(bindings.findByCoordinate(coordinate))
                .thenReturn(Optional.of(ExternalIdentity.bind(coordinate, ACTOR, NOW)));

        link();

        verify(bindings, never()).saveAndFlush(any());
        verifyNoInteractions(events);
    }

    @Test
    void rejectsAnExternalAccountAlreadyLinkedToSomeoneElse() {
        when(bindings.findByCoordinate(coordinate))
                .thenReturn(Optional.of(ExternalIdentity.bind(coordinate, "another-user", NOW)));

        assertRejected(this::link, EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT);
    }

    @Test
    void rejectsReplacingAnExistingBindingOnTheSameConnection() {
        when(bindings.existsByOrganizationIdAndUserIdAndConnectionId(ORGANIZATION, ACTOR, CONNECTION))
                .thenReturn(true);

        assertRejected(this::link, EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT);
    }

    @Test
    void keepsAReservedExternalIdentityWithItsIntendedMember() {
        when(claims.findByCoordinate(coordinate)).thenReturn(Optional.of(
                PreProvisionedLoginSubject.claim(ORGANIZATION, "different-member", coordinate, NOW)));

        assertRejected(this::link, EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT);
    }

    @Test
    void cannotBypassARevokedClaimEvenForTheSameMember() {
        var claim = PreProvisionedLoginSubject.claim(ORGANIZATION, membership.getId(), coordinate, NOW);
        claim.revoke(NOW);
        when(claims.findByCoordinate(coordinate)).thenReturn(Optional.of(claim));

        assertRejected(this::link, EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT);
    }

    @Test
    void aFirstLoginGrantCannotAttachToAMemberThatAcquiredAnAccountElsewhere() {
        var claim = PreProvisionedLoginSubject.directoryFirstLogin(ORGANIZATION, membership.getId(), coordinate, NOW);
        when(claims.findByCoordinate(coordinate)).thenReturn(Optional.of(claim));
        when(memberships.findByOrganizationIdAndId(ORGANIZATION, membership.getId())).thenReturn(Optional.of(membership));

        assertRejected(() -> service.associate(assertion), EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE);
        assertRejected(this::link, EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT);
        verify(accounts, never()).save(any());
    }

    @Test
    void aConsumedGrantOnlyAllowsRetryOfTheActorsExistingBinding() {
        var claim = PreProvisionedLoginSubject.directoryFirstLogin(ORGANIZATION, membership.getId(), coordinate, NOW);
        claim.consume(NOW);
        when(claims.findByCoordinate(coordinate)).thenReturn(Optional.of(claim));
        assertRejected(this::link, EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT);
        when(bindings.findByCoordinate(coordinate)).thenReturn(Optional.of(ExternalIdentity.bind(coordinate, ACTOR, NOW)));
        link();
        verify(bindings, never()).saveAndFlush(any());
        verifyNoInteractions(events);
    }

    @Test
    void rejectsReplacedMembershipOrStaleAuthority() {
        assertRejected(() -> service.linkVerifiedActor(
                        assertion, ACTOR, "old-member", membership.getAuthorityVersion(), PROOF_EXPIRY, authority),
                EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE);
        assertRejected(() -> service.linkVerifiedActor(
                        assertion, ACTOR, membership.getId(), membership.getAuthorityVersion() - 1,
                        PROOF_EXPIRY, authority), EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE);
        verifyNoInteractions(claims);
    }

    @Test
    void checksProofExpiryAfterAcquiringMembershipAuthorityWithoutReadingBindings() {
        assertRejected(() -> service.linkVerifiedActor(
                        assertion, ACTOR, membership.getId(), membership.getAuthorityVersion(), NOW, authority),
                EnterpriseIdentityAssociationFailure.ACCOUNT_REAUTHENTICATION_REQUIRED);

        var order = inOrder(authority, accounts, memberships);
        order.verify(authority).run();
        order.verify(accounts).findLockedFreshById(ACTOR);
        order.verify(memberships).lockActiveAuthorityForRead(
                ORGANIZATION, membership.getId(), ACTOR, membership.getAuthorityVersion());
        verifyNoInteractions(claims);
        verify(bindings, never()).findByCoordinate(any());
    }

    @Test
    void rejectsDisabledAndMergedAccounts() {
        account.setStatus(UserStatus.DISABLED);
        assertRejected(this::link, EnterpriseIdentityAssociationFailure.ACCOUNT_UNAVAILABLE);
        account.setStatus(UserStatus.ACTIVE);
        account.setMergedToUserId("merge-target");
        assertRejected(this::link, EnterpriseIdentityAssociationFailure.ACCOUNT_UNAVAILABLE);
    }

    @Test
    void requiresActiveIdentityCoreAndSupportedSubjectType() {
        assertRejected(() -> service.linkVerifiedActor(assertion(new SubjectType("unknown")), ACTOR,
                        membership.getId(), membership.getAuthorityVersion(), PROOF_EXPIRY, authority),
                EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH);
        when(activation.modeFor(Optional.of(ORGANIZATION))).thenReturn(IdentityCoreMode.SHADOW);
        assertRejected(this::link, EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH);
    }

    @Test
    void onConcurrentIdentityInsertRunsAuthorityAgainAndDeniesAnExistingDifferentOwner() {
        when(bindings.findByCoordinate(coordinate)).thenReturn(
                Optional.empty(), Optional.of(ExternalIdentity.bind(coordinate, "another-user", NOW)));
        when(bindings.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("fixture conflict"));

        assertThatThrownBy(this::link).isInstanceOfSatisfying(EnterpriseIdentityAssociationException.class,
                failure -> assertThat(failure.getFailure())
                        .isEqualTo(EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT));

        verify(authority, times(2)).run();
        verify(transactions, times(2)).rollback(any());
        verifyNoInteractions(events);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ldap_entry_uuid", "ad_object_guid", "ldap_authentik_uid"})
    void releasedLdapReservationCannotLogInAndAllowsExplicitLinkWithoutEnrollment(String subjectType) {
        var ldap = assertion(new SubjectType(subjectType));
        var ldapCoordinate = ExternalIdentityCoordinate.from(ldap);
        var pending = OrganizationMembership.provisioned(ORGANIZATION, MembershipSourceType.MANUAL,
                "pending", "Employee", null, NOW);
        var claim = PreProvisionedLoginSubject.directoryFirstLogin(ORGANIZATION, pending.getId(), ldapCoordinate, NOW);
        when(claims.findByCoordinate(ldapCoordinate)).thenReturn(Optional.of(claim));
        when(memberships.findByOrganizationIdAndId(ORGANIZATION, pending.getId())).thenReturn(Optional.of(pending));
        assertRejected(() -> service.linkVerifiedActor(ldap, ACTOR, membership.getId(), membership.getAuthorityVersion(),
                PROOF_EXPIRY, authority), EnterpriseIdentityAssociationFailure.CORRELATION_CONFLICT);

        claim.revoke(NOW);
        assertRejected(() -> service.associateLdapWithAuthorityCheck(ldap, null, authority),
                EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE);

        when(bindings.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        service.linkVerifiedActor(ldap, ACTOR, membership.getId(), membership.getAuthorityVersion(),
                PROOF_EXPIRY, authority);
        var saved = ArgumentCaptor.forClass(ExternalIdentity.class);
        verify(bindings).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getUserId()).isEqualTo(ACTOR);
        assertThat(saved.getValue().coordinate()).isEqualTo(ldapCoordinate);
        verifyNoInteractions(events);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ldap_entry_uuid", "ad_object_guid", "ldap_authentik_uid"})
    void ldapEmailCollisionBlocksAnExactFirstLoginClaimButAllowsAnExistingBinding(String subjectType) {
        var ldap = assertion(new SubjectType(subjectType));
        var ldapCoordinate = ExternalIdentityCoordinate.from(ldap);
        String email = "employee@example.com";
        var pending = OrganizationMembership.provisioned(ORGANIZATION, MembershipSourceType.MANUAL,
                "pending", "Employee", null, NOW);
        var claim = PreProvisionedLoginSubject.directoryFirstLogin(ORGANIZATION, pending.getId(), ldapCoordinate, NOW);
        when(claims.findByCoordinate(ldapCoordinate)).thenReturn(Optional.of(claim));
        when(memberships.findByOrganizationIdAndId(ORGANIZATION, pending.getId())).thenReturn(Optional.of(pending));
        when(accounts.findByEmailIgnoreCase(email)).thenReturn(Optional.of(account));
        assertRejected(() -> service.associateLdapWithAuthorityCheck(ldap, email, authority),
                EnterpriseIdentityAssociationFailure.EXPLICIT_LINK_REQUIRED);
        assertThat(claim.isActive()).isTrue();
        verify(accounts, never()).save(any());

        claim.revoke(NOW);
        when(bindings.findByCoordinate(ldapCoordinate)).thenReturn(Optional.of(ExternalIdentity.bind(ldapCoordinate, ACTOR, NOW)));
        when(bindings.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        when(accounts.findById(ACTOR)).thenReturn(Optional.of(account));
        when(memberships.findCurrentByOrganizationIdAndUserId(ORGANIZATION, ACTOR)).thenReturn(Optional.of(membership));
        assertThat(service.associateLdapWithAuthorityCheck(ldap, email, authority).userId()).isEqualTo(ACTOR);
        verify(accounts, times(1)).findByEmailIgnoreCase(email);
    }

    @Test
    void ldapCannotUseVerifiedEmailOrOidcProvisioningAndUnknownSubjectsCannotEnterLdap() {
        var ldap = assertion(new SubjectType("ldap_authentik_uid"));
        var withEmail = new IdentityAssertion(ldap.organizationId(), ldap.connectionId(), ldap.issuer(), ldap.subject(),
                Optional.of(new VerifiedEmail("employee@example.com")), ldap.loginName(), ldap.displayName(),
                ldap.avatarUrl(), ldap.assurance(), NOW, Map.of());
        assertRejected(() -> service.associate(withEmail, IdentityCorrelationPolicySettings.verifiedEmailWithJit()),
                EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH);
        assertRejected(() -> service.associateLdapWithAuthorityCheck(withEmail, null, authority),
                EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH);
        var unknown = assertion(new SubjectType("ldap_unknown"));
        assertRejected(() -> service.associateLdapWithAuthorityCheck(unknown, null, authority),
                EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH);
        assertRejected(() -> service.linkVerifiedActor(unknown, ACTOR, membership.getId(), membership.getAuthorityVersion(),
                PROOF_EXPIRY, authority), EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH);
        verifyNoInteractions(claims, namespace);
    }

    @Test
    void casEmailConflictLeavesTheExactPreauthorizationUnconsumed() {
        var cas = assertion(SubjectType.CAS);
        var coordinate = ExternalIdentityCoordinate.from(cas);
        var pending = OrganizationMembership.provisioned(ORGANIZATION, MembershipSourceType.MANUAL,
                "pending", "Employee", null, NOW);
        var claim = PreProvisionedLoginSubject.directoryFirstLogin(ORGANIZATION, pending.getId(), coordinate, NOW);
        when(claims.findByCoordinate(coordinate)).thenReturn(Optional.of(claim));
        when(memberships.findByOrganizationIdAndId(ORGANIZATION, pending.getId())).thenReturn(Optional.of(pending));
        String email = "employee@example.com";
        when(accounts.findByEmailIgnoreCase(email)).thenReturn(Optional.of(account));

        assertRejected(() -> service.associateCasWithAuthorityCheck(cas, email, authority),
                EnterpriseIdentityAssociationFailure.EXPLICIT_LINK_REQUIRED);
        assertThat(claim.isActive()).isTrue();
        verify(accounts, never()).save(any());
    }

    @Test
    void casSelfLinkAuditsItsBindingWithoutTriggeringDefaultEnrollment() {
        var cas = assertion(SubjectType.CAS);
        var coordinate = ExternalIdentityCoordinate.from(cas);
        when(bindings.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));

        service.linkVerifiedActor(cas, ACTOR, membership.getId(), membership.getAuthorityVersion(),
                PROOF_EXPIRY, authority);

        var saved = ArgumentCaptor.forClass(ExternalIdentity.class);
        verify(bindings).saveAndFlush(saved.capture());
        assertThat(saved.getValue().coordinate()).isEqualTo(coordinate);
        assertThat(saved.getValue().getUserId()).isEqualTo(ACTOR);
        verify(events).publishEvent(new OrganizationCasIdentityLinkedEvent(
                ACTOR, ORGANIZATION, CONNECTION, saved.getValue().getId(), false));
        verify(events, never()).publishEvent(any(NamespaceEnrollmentIdentityEvent.EnterpriseBinding.class));
    }

    @Test
    void samlCannotUseOidcEnrollmentPolicy() {
        assertRejected(() -> service.associate(assertion(SubjectType.SAML),
                IdentityCorrelationPolicySettings.verifiedEmailWithJit()), EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH);
        verifyNoInteractions(claims, memberships, namespace, transactions);
    }

    @Test
    void samlEmailConflictLeavesTheExactPreauthorizationUnconsumed() {
        var saml = assertion(SubjectType.SAML);
        var coordinate = ExternalIdentityCoordinate.from(saml);
        var pending = OrganizationMembership.provisioned(ORGANIZATION, MembershipSourceType.MANUAL,
                "pending", "Employee", null, NOW);
        var claim = PreProvisionedLoginSubject.directoryFirstLogin(ORGANIZATION, pending.getId(), coordinate, NOW);
        when(claims.findByCoordinate(coordinate)).thenReturn(Optional.of(claim));
        when(memberships.findByOrganizationIdAndId(ORGANIZATION, pending.getId())).thenReturn(Optional.of(pending));
        String email = "employee@example.com";
        when(accounts.findByEmailIgnoreCase(email)).thenReturn(Optional.of(account));

        assertRejected(() -> service.associateSamlWithAuthorityCheck(saml, email, authority),
                EnterpriseIdentityAssociationFailure.EXPLICIT_LINK_REQUIRED);
        assertThat(claim.isActive()).isTrue();
        verify(accounts, never()).save(any());
    }

    @Test
    void samlSelfLinkAuditsItsBindingWithoutTriggeringDefaultEnrollment() {
        var saml = assertion(SubjectType.SAML);
        var coordinate = ExternalIdentityCoordinate.from(saml);
        when(bindings.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));

        service.linkVerifiedActor(saml, ACTOR, membership.getId(), membership.getAuthorityVersion(),
                PROOF_EXPIRY, authority);

        var saved = ArgumentCaptor.forClass(ExternalIdentity.class);
        verify(bindings).saveAndFlush(saved.capture());
        assertThat(saved.getValue().coordinate()).isEqualTo(coordinate);
        assertThat(saved.getValue().getUserId()).isEqualTo(ACTOR);
        verify(events).publishEvent(new OrganizationSamlIdentityLinkedEvent(
                ACTOR, ORGANIZATION, CONNECTION, saved.getValue().getId(), false));
        verify(events, never()).publishEvent(any(NamespaceEnrollmentIdentityEvent.EnterpriseBinding.class));
    }

    @Test
    void samlFirstLoginConsumesItsRegistrationAndChangedEmailReturnsToSameMember() {
        var saml = assertion(SubjectType.SAML);
        var coordinate = ExternalIdentityCoordinate.from(saml);
        var pending = OrganizationMembership.provisioned(ORGANIZATION, MembershipSourceType.MANUAL,
                null, "Employee", null, NOW);
        var registration = PreProvisionedLoginSubject.directoryFirstLogin(ORGANIZATION, pending.getId(), coordinate, NOW);
        when(claims.findByCoordinate(coordinate)).thenReturn(Optional.of(registration));
        when(memberships.findByOrganizationIdAndId(ORGANIZATION, pending.getId())).thenReturn(Optional.of(pending));
        when(accounts.save(any())).thenAnswer(call -> call.getArgument(0));
        when(bindings.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));

        var first = service.associateSamlWithAuthorityCheck(saml, "first@example.com", authority);
        assertThat(first.accountCreated()).isTrue();
        assertThat(registration.isConsumed()).isTrue();
        assertThat(pending.getUserId()).isEqualTo(first.userId());
        var saved = ArgumentCaptor.forClass(ExternalIdentity.class);
        verify(bindings).saveAndFlush(saved.capture());
        when(bindings.findByCoordinate(coordinate)).thenReturn(Optional.of(saved.getValue()));
        when(memberships.lockActiveAuthorityForRead(ORGANIZATION, pending.getId(), first.userId(),
                pending.getAuthorityVersion())).thenReturn(true);
        when(accounts.findLockedFreshById(first.userId())).thenReturn(Optional.of(new UserAccount(first.userId(), "Renamed", null, null)));
        when(memberships.findCurrentByOrganizationIdAndUserId(ORGANIZATION, first.userId())).thenReturn(Optional.of(pending));
        var repeat = service.associateSamlWithAuthorityCheck(saml, "changed@example.com", authority);
        assertThat(repeat.userId()).isEqualTo(first.userId());
        assertThat(repeat.membershipId()).isEqualTo(first.membershipId());
        assertThat(repeat.externalIdentityId()).isEqualTo(first.externalIdentityId());
        verify(accounts, times(1)).save(any());
        verify(events, never()).publishEvent(any(NamespaceEnrollmentIdentityEvent.EnterpriseBinding.class));
    }

    private void link() {
        service.linkVerifiedActor(
                assertion, ACTOR, membership.getId(), membership.getAuthorityVersion(), PROOF_EXPIRY, authority);
    }

    private void assertRejected(Runnable action, EnterpriseIdentityAssociationFailure reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(EnterpriseIdentityAssociationException.class,
                failure -> assertThat(failure.getFailure()).isEqualTo(reason));
        verify(bindings, never()).saveAndFlush(any());
        verifyNoInteractions(events);
    }

    private static IdentityAssertion assertion(SubjectType type) {
        return new IdentityAssertion(Optional.of(ORGANIZATION), CONNECTION, URI.create("https://idp.example.com"),
                new SubjectRef(type, "test-subject"), Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty(), Set.of(), NOW, Map.of());
    }
}
