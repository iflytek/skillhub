package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.iflytek.skillhub.auth.connection.ldap.LdapAccessProperties;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryClient;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryIdentity;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociation;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentity;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationService;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.association.PreProvisionedLoginSubject;
import com.iflytek.skillhub.auth.federation.association.PreProvisionedLoginSubjectRepository;
import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
import com.iflytek.skillhub.auth.federation.core.IdentityCorrelationStage;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.auth.local.LocalAuthService;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.auth.repository.UserRoleBindingRepository;
import com.iflytek.skillhub.auth.session.IdentitySessionOriginService;
import com.iflytek.skillhub.auth.session.PlatformSessionService;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.security.AuthFailureThrottleService;
import com.iflytek.skillhub.service.EnterpriseLdapConnectionService.ActiveConnection;
import com.iflytek.skillhub.service.directory.LdapBatchRegistration;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;

class EnterpriseLdapAuthServiceTest {
    private static final String ORG = "org-1";
    private static final String CONNECTION = "directory-1";
    private static final String USER = "user-1";
    private static final String SUBJECT = "92e75bea-7ac2-4f60-9485-085b81c58c41";
    private static final String LDAP_PASSWORD = "directory-password-proof";
    private static final String CURRENT_PASSWORD = "platform-password-proof";
    private static final String SERVICE_PASSWORD = "service-password-proof";
    private static final Instant NOW = Instant.parse("2026-12-07T10:00:00Z");
    private static final ActiveConnection SNAPSHOT = new ActiveConnection(
            ORG, CONNECTION, "revision-1", "public-handle", "Company directory", null, 1L);

    private final EnterpriseLdapConnectionService connections = mock(EnterpriseLdapConnectionService.class);
    private final LdapDirectoryClient directory = mock(LdapDirectoryClient.class);
    private final EnterpriseIdentityAssociationService associations = mock(EnterpriseIdentityAssociationService.class);
    private final OrganizationRepository organizations = mock(OrganizationRepository.class);
    private final OrganizationMembershipRepository memberships = mock(OrganizationMembershipRepository.class);
    private final UserAccountRepository accounts = mock(UserAccountRepository.class);
    private final ExternalIdentityRepository identities = mock(ExternalIdentityRepository.class);
    private final PlatformSessionService sessions = mock(PlatformSessionService.class);
    private final IdentitySessionOriginService origins = mock(IdentitySessionOriginService.class);
    private final LocalAuthService localAuth = mock(LocalAuthService.class);
    private final Map<String, String> pending = new HashMap<>();
    private final PreProvisionedLoginSubjectRepository claims = mock(PreProvisionedLoginSubjectRepository.class);
    private final LdapBatchRegistration batches = mock(LdapBatchRegistration.class);
    private final EnterpriseLoginConfirmationStore confirmations = mock(EnterpriseLoginConfirmationStore.class);
    private EnterpriseLdapAuthService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> redisValues = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(redisValues);
        doAnswer(call -> {
            assertThat((Duration) call.getArgument(2)).isEqualTo(Duration.ofMinutes(5));
            pending.put(call.getArgument(0), call.getArgument(1));
            return null;
        }).when(redisValues).set(anyString(), anyString(), any(Duration.class));
        when(redisValues.getAndDelete(anyString())).thenAnswer(call -> pending.remove(call.getArgument(0)));

        var access = new LdapAccessProperties();
        access.setEnabled(true);
        access.setSelfLinkEnabled(true);
        access.setAllowedOrganizations(Set.of("acme"));
        var beans = new StaticListableBeanFactory(Map.of("enterpriseIdentityAssociationService", associations));
        service = new EnterpriseLdapAuthService(connections, mock(LoginConnectionRepository.class), access, directory,
                beans.getBeanProvider(EnterpriseIdentityAssociationService.class), identities,
                organizations, memberships, accounts, mock(UserRoleBindingRepository.class),
                sessions, origins, localAuth,
                mock(AuthFailureThrottleService.class), redis, new ObjectMapper().registerModule(new JavaTimeModule()),
                mock(PlatformTransactionManager.class), Clock.fixed(NOW, ZoneOffset.UTC),
                new SkillWebUrls("https://skills.example/portal/"), claims, batches, confirmations);
        var organization = mock(Organization.class);
        when(organization.getSlug()).thenReturn("acme");
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        when(organizations.findById(ORG)).thenReturn(Optional.of(organization));
        var membership = mock(OrganizationMembership.class);
        when(membership.getId()).thenReturn("member-1");
        when(membership.getStatus()).thenReturn(OrganizationMembershipStatus.ACTIVE);
        when(memberships.findCurrentByOrganizationIdAndUserId(ORG, USER)).thenReturn(Optional.of(membership));
        when(localAuth.canReauthenticate(USER)).thenReturn(true);
        when(connections.requireActive(ORG, CONNECTION)).thenReturn(SNAPSHOT);
    }

    @Test
    void confirmationDoesNotExposeCredentialsAndOnlyOriginalSessionCanConsumeItOnce() {
        when(connections.secret(SNAPSHOT)).thenReturn(SERVICE_PASSWORD);
        when(directory.authenticate(null, SERVICE_PASSWORD, "employee", LDAP_PASSWORD)).thenReturn(
                new LdapDirectoryIdentity(SUBJECT, "employee", "Employee", "ordinary@example.com"));
        when(connections.coordinate(SNAPSHOT, SUBJECT)).thenReturn(new ExternalIdentityCoordinate(Optional.of(ORG),
                CONNECTION, URI.create("urn:skillhub:ldap:directory"), new SubjectRef(new SubjectType("ldap_entry_uuid"), SUBJECT)));
        var original = browser();
        var ticket = service.prepareLink(ORG, CONNECTION, "employee", LDAP_PASSWORD, CURRENT_PASSWORD, "127.0.0.1", original);
        assertThat(ticket.accountName()).isEqualTo("employee");
        assertThat(pending.values()).singleElement().satisfies(value -> assertThat(value)
                .doesNotContain(LDAP_PASSWORD, CURRENT_PASSWORD, SERVICE_PASSWORD, "ordinary@example.com"));

        assertThatThrownBy(() -> service.confirmLink(ORG, CONNECTION, ticket.attempt(), browser()))
                .isInstanceOf(DomainBadRequestException.class);
        service.confirmLink(ORG, CONNECTION, ticket.attempt(), original);
        assertThatThrownBy(() -> service.confirmLink(ORG, CONNECTION, ticket.attempt(), original))
                .isInstanceOf(DomainBadRequestException.class);

        var assertion = ArgumentCaptor.forClass(IdentityAssertion.class);
        verify(associations).linkVerifiedActor(assertion.capture(), eq(USER), eq("member-1"), anyLong(),
                eq(NOW.plus(Duration.ofMinutes(5))), any(Runnable.class));
        assertThat(assertion.getValue().subject().value()).isEqualTo(SUBJECT);
        assertThat(assertion.getValue().email()).isEmpty();
        verifyNoInteractions(sessions, origins);
    }

    @ParameterizedTest
    @CsvSource({"/skills/acme/shared?tab=readme#details, /skills/acme/shared?tab=readme#details",
            "/portal/%6cogin/organization-confirmation, /", "/skills/acme/shared?%63ode=opaque, /"})
    void successfulBindRecordsRevisionAndReturnsToSafeDestination(String target, String expected) {
        when(connections.requireActive(SNAPSHOT.publicHandle())).thenReturn(SNAPSHOT);
        when(connections.secret(SNAPSHOT)).thenReturn(SERVICE_PASSWORD);
        when(directory.authenticate(null, SERVICE_PASSWORD, "employee", LDAP_PASSWORD)).thenReturn(
                new LdapDirectoryIdentity(SUBJECT, "employee", "Employee", null));
        when(connections.coordinate(SNAPSHOT, SUBJECT)).thenReturn(new ExternalIdentityCoordinate(Optional.of(ORG),
                CONNECTION, URI.create("urn:skillhub:ldap:directory"), new SubjectRef(new SubjectType("ldap_entry_uuid"), SUBJECT)));
        var result = new EnterpriseIdentityAssociation("identity", USER, "member-1",
                IdentityCorrelationStage.PRE_PROVISIONED_SUBJECT, false);
        when(associations.associateLdapWithAuthorityCheck(any(), eq(null), any())).thenReturn(result);
        var account = new UserAccount(USER, "Employee", null, "");
        when(accounts.findLockedFreshById(USER)).thenReturn(Optional.of(account));
        var member = memberships.findCurrentByOrganizationIdAndUserId(ORG, USER).orElseThrow();
        when(memberships.findByOrganizationIdAndId(ORG, "member-1")).thenReturn(Optional.of(member));
        when(memberships.lockActiveAuthorityForRead(ORG, "member-1", USER, 0)).thenReturn(true);
        var identity = mock(ExternalIdentity.class);
        when(identity.isActive()).thenReturn(true);
        when(identity.getConnectionId()).thenReturn(CONNECTION);
        when(identity.getUserId()).thenReturn(USER);
        when(identities.findByOrganizationIdAndId(ORG, "identity")).thenReturn(Optional.of(identity));
        var organization = organizations.findById(ORG).orElseThrow();
        var request = new MockHttpServletRequest();
        assertThat(service.login(SNAPSHOT.publicHandle(), "employee", LDAP_PASSWORD, target, "127.0.0.1", request))
                .isEqualTo(expected);

        var order = inOrder(sessions, origins);
        order.verify(sessions).establishSession(any(PlatformPrincipal.class), eq(request));
        order.verify(origins).recordLdap(request.getSession().getId(), USER, organization, member, CONNECTION,
                "revision-1", result);
    }

    @Test
    void batchBindCreatesOnlyAnAttemptAndCannotClaimAReplacementGeneration() {
        when(connections.requireActive(SNAPSHOT.publicHandle())).thenReturn(SNAPSHOT);
        when(connections.secret(SNAPSHOT)).thenReturn(SERVICE_PASSWORD);
        when(directory.authenticate(null, SERVICE_PASSWORD, "employee", LDAP_PASSWORD)).thenReturn(
                new LdapDirectoryIdentity(SUBJECT, "employee", "Employee", null));
        var coordinate = new ExternalIdentityCoordinate(Optional.of(ORG), CONNECTION,
                URI.create("urn:skillhub:ldap:directory"), new SubjectRef(new SubjectType("ldap_entry_uuid"), SUBJECT));
        when(connections.coordinate(SNAPSHOT, SUBJECT)).thenReturn(coordinate);
        var claim = mock(PreProvisionedLoginSubject.class);
        when(claim.getId()).thenReturn("registration");
        when(claim.isActive()).thenReturn(true);
        when(claim.isFirstLoginOnly()).thenReturn(true);
        when(claim.getUpdatedAt()).thenReturn(NOW.minusSeconds(10));
        when(claim.getAdmissionGeneration()).thenReturn(1L);
        when(claims.findByCoordinate(coordinate)).thenReturn(Optional.of(claim));
        var request = new MockHttpServletRequest();
        var session = request.getSession().getId();
        String token = "d" + "x".repeat(43);
        var pending = ArgumentCaptor.forClass(EnterpriseLoginConfirmationStore.PendingLdap.class);
        when(confirmations.saveLdap(pending.capture(), eq(session))).thenReturn(token);
        assertThat(service.login(SNAPSHOT.publicHandle(), "employee", LDAP_PASSWORD, "/login", "127.0.0.1", request))
                .isEqualTo("/login/organization-confirmation?attempt=" + token);
        verifyNoInteractions(associations, sessions, origins);
        assertThat(pending.getValue().returnTo()).isEqualTo("/");
        when(confirmations.ldap(token, session, true)).thenReturn(pending.getValue());
        when(claim.getAdmissionGeneration()).thenReturn(2L);
        when(associations.confirmLdapAdmission(any(), eq(null), eq("registration"), eq(1L), any()))
                .thenAnswer(call -> {
                    call.getArgument(4, Runnable.class).run();
                    throw new AssertionError("Old proof reached association");
                });
        assertThatThrownBy(() -> service.confirm(token, request)).isInstanceOf(DomainBadRequestException.class);
        verifyNoInteractions(sessions, origins);
    }

    @Test
    void wrongPlatformPasswordPreventsTheDirectoryRequestAndCreatesNoAttempt() {
        doThrow(new AuthFlowException(HttpStatus.UNAUTHORIZED, "error.auth.required"))
                .when(localAuth).reauthenticate(USER, CURRENT_PASSWORD);
        assertThatThrownBy(() -> service.prepareLink(ORG, CONNECTION, "employee", LDAP_PASSWORD,
                CURRENT_PASSWORD, "127.0.0.1", browser())).isInstanceOf(DomainBadRequestException.class);
        verifyNoInteractions(directory, associations);
        assertThat(pending).isEmpty();
    }

    private static MockHttpServletRequest browser() {
        var request = new MockHttpServletRequest();
        var principal = new PlatformPrincipal(USER, "Employee", null, null, "local", Set.of("USER"));
        request.setUserPrincipal(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        request.getSession().setAttribute("platformPrincipal", principal);
        return request;
    }
}
