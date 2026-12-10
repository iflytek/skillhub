package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.local.LocalAuthService;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.service.OrganizationOidcSelfLinkService.ActorProof;
import com.iflytek.skillhub.repository.OrganizationQueryRepository;
import com.iflytek.skillhub.repository.OrganizationQueryRepository.OidcConnectionAvailability;
import com.nimbusds.jwt.JWTClaimsSet;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class OrganizationOidcSelfLinkServiceTest {
    private static final String ORGANIZATION_ID = "org-1";
    private static final String USER_ID = "user-1";
    private static final String MEMBERSHIP_ID = "member-1";
    private static final String HANDLE = "handle-1";
    private static final String REVISION = "revision-1";
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    private final EnterpriseIdentityRolloutProperties rollout = new EnterpriseIdentityRolloutProperties();
    private final IdentityCoreActivation identityCore = mock(IdentityCoreActivation.class);
    private final LocalAuthService localAuth = mock(LocalAuthService.class);
    private final OrganizationRepository organizations = mock(OrganizationRepository.class);
    private final OrganizationMembershipRepository memberships = mock(OrganizationMembershipRepository.class);
    private final LoginConnectionRepository connections = mock(LoginConnectionRepository.class);
    private final EnterpriseLoginStartService transactions = mock(EnterpriseLoginStartService.class);
    private final OrganizationQueryRepository queries = mock(OrganizationQueryRepository.class);
    private final OrganizationOidcSelfLinkService service = new OrganizationOidcSelfLinkService(rollout, identityCore,
            localAuth, organizations, memberships, connections, transactions, queries, Clock.fixed(NOW, ZoneOffset.UTC));
    private final LoginConnection connection = mock(LoginConnection.class);
    private final OrganizationMembership membership = mock(OrganizationMembership.class);
    private final MockHttpServletRequest request = browser(USER_ID);

    @BeforeEach
    void setUp() {
        rollout.setOidcLoginEnabled(true);
        rollout.setOrganizationAllowlist(Set.of(ORGANIZATION_ID));
        when(identityCore.modeFor(Optional.of(ORGANIZATION_ID))).thenReturn(IdentityCoreMode.ACTIVE);
        var organization = mock(Organization.class);
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        when(organizations.findById(ORGANIZATION_ID)).thenReturn(Optional.of(organization));
        var organizationMembership = Optional.of(membership);
        when(memberships.findCurrentByOrganizationIdAndUserId(ORGANIZATION_ID, USER_ID))
                .thenReturn(organizationMembership);
        when(membership.getId()).thenReturn(MEMBERSHIP_ID);
        when(membership.getStatus()).thenReturn(OrganizationMembershipStatus.ACTIVE);
        when(membership.getAuthorityVersion()).thenReturn(4L);
        when(localAuth.canReauthenticate(USER_ID)).thenReturn(true);
        when(connections.findByPublicHandle(HANDLE)).thenReturn(Optional.of(connection));
        when(connection.getOrganizationId()).thenReturn(ORGANIZATION_ID);
        when(connection.getPublicHandle()).thenReturn(HANDLE);
        when(connection.getDisplayName()).thenReturn("Company sign-in");
        when(connection.getStatus()).thenReturn(LoginConnectionStatus.ACTIVE);
        when(connection.getActiveRevisionId()).thenReturn(REVISION);
        when(connection.getAdapterKey()).thenReturn(LoginConnection.OIDC_ADAPTER_KEY);
    }

    @Test
    void defaultOffAndNonActiveIdentityCoreHideAllOptionsAndDoNotReadConnections() {
        assertThat(service.options(ORGANIZATION_ID, request).connections()).isEmpty();
        assertThatThrownBy(() -> service.start(ORGANIZATION_ID, HANDLE, "fixture-password", request))
                .isInstanceOf(DomainBadRequestException.class);
        rollout.setOidcSelfLinkEnabled(true);
        when(identityCore.modeFor(Optional.of(ORGANIZATION_ID))).thenReturn(IdentityCoreMode.SHADOW);
        assertThat(service.options(ORGANIZATION_ID, request).connections()).isEmpty();
        verifyNoInteractions(connections, transactions, localAuth);
    }

    @Test
    void organizationListHidesLinkActionButShowsPersistedBindingWithSelfLinkOff() {
        var page = List.of(ORGANIZATION_ID, "other-org");
        when(queries.findOidcConnectionAvailability(USER_ID, List.of(ORGANIZATION_ID)))
                .thenReturn(List.of(new OidcConnectionAvailability(ORGANIZATION_ID, HANDLE, "Company sign-in", true, false)));
        var availability = service.discoverForActiveMemberships(USER_ID, page);
        assertThat(availability.linked()).containsExactly(ORGANIZATION_ID);
        assertThat(availability.linkable()).isEmpty();
        verifyNoInteractions(localAuth);
    }

    @Test
    void organizationListCanOfferASecondConnectionWithoutHidingTheFirstBinding() {
        rollout.setOidcSelfLinkEnabled(true);
        when(queries.findOidcConnectionAvailability(USER_ID, List.of(ORGANIZATION_ID)))
                .thenReturn(List.of(
                        new OidcConnectionAvailability(ORGANIZATION_ID, HANDLE, "Company sign-in", true, false),
                        new OidcConnectionAvailability(ORGANIZATION_ID, "another", "Other sign-in", false, true)));

        var availability = service.discoverForActiveMemberships(USER_ID, List.of("other-org", ORGANIZATION_ID));
        assertThat(availability.linked()).containsExactly(ORGANIZATION_ID);
        assertThat(availability.linkable()).containsExactly(ORGANIZATION_ID);
        assertThat(service.options(ORGANIZATION_ID, request).connections()).singleElement()
                .extracting(option -> option.publicHandle()).isEqualTo("another");

        when(localAuth.canReauthenticate(USER_ID)).thenReturn(false);
        assertThat(service.discoverForActiveMemberships(USER_ID, List.of(ORGANIZATION_ID)).linkable()).isEmpty();
        assertThat(service.options(ORGANIZATION_ID, request).connections()).isEmpty();
    }

    @Test
    void authenticatedMemberSeesOnlyPublicLabelAndHandleOfTheEligibleConnection() {
        rollout.setOidcSelfLinkEnabled(true);
        when(queries.findOidcConnectionAvailability(USER_ID, List.of(ORGANIZATION_ID)))
                .thenReturn(List.of(new OidcConnectionAvailability(ORGANIZATION_ID, HANDLE, "Company sign-in", false, true)));
        assertThat(service.options(ORGANIZATION_ID, request).connections()).singleElement()
                .satisfies(option -> {
                    assertThat(option.publicHandle()).isEqualTo(HANDLE);
                    assertThat(option.displayName()).isEqualTo("Company sign-in");
                });
        when(localAuth.canReauthenticate(USER_ID)).thenReturn(false);
        assertThat(service.options(ORGANIZATION_ID, request).connections()).isEmpty();
    }

    @Test
    void bearerAndMerelyAuthenticatedPrincipalCannotSupplyBrowserProof() {
        rollout.setOidcSelfLinkEnabled(true);
        var noSession = browser(USER_ID);
        noSession.getSession(false).invalidate();
        assertThatThrownBy(() -> service.options(ORGANIZATION_ID, noSession))
                .isInstanceOf(DomainForbiddenException.class);

        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer fixture");
        assertThatThrownBy(() -> service.start(ORGANIZATION_ID, HANDLE, "fixture-password", request))
                .isInstanceOf(DomainForbiddenException.class);
        verifyNoInteractions(localAuth, transactions);
    }

    @Test
    void wrongPasswordLeavesSessionIntactAndDoesNotCreateAnOidcTransaction() {
        rollout.setOidcSelfLinkEnabled(true);
        var session = request.getSession(false);
        doThrow(new AuthFlowException(HttpStatus.UNAUTHORIZED, "error.auth.local.invalidCredentials"))
                .when(localAuth).reauthenticate(USER_ID, "wrong-password");

        assertThatThrownBy(() -> service.start(ORGANIZATION_ID, HANDLE, "wrong-password", request))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessage("error.auth.enterprise.linkPasswordInvalid");
        assertThat(request.getSession(false)).isSameAs(session);
        verifyNoInteractions(transactions);
    }

    @Test
    void selectedConnectionMustBelongToTheMemberOrganizationBeforePasswordVerification() {
        rollout.setOidcSelfLinkEnabled(true);
        when(connection.getOrganizationId()).thenReturn("org-2");
        assertThatThrownBy(() -> service.start(ORGANIZATION_ID, HANDLE, "fixture-password", request))
                .isInstanceOf(DomainBadRequestException.class);
        verify(localAuth, never()).reauthenticate(any(), any());
        verifyNoInteractions(transactions);
    }

    @Test
    void validProofRequiresTheSameSessionAndMembershipVersionWithinItsOriginalFiveMinutes() {
        var proof = startAndCaptureProof();
        assertThat(proof.userId()).isEqualTo(USER_ID);
        assertThat(proof.membershipId()).isEqualTo(MEMBERSHIP_ID);
        assertThat(proof.sessionHash()).hasSize(64).isNotEqualTo(request.getSession(false).getId());
        service.requireProof(ORGANIZATION_ID, proof, request);

        assertThatThrownBy(() -> service.requireProof(ORGANIZATION_ID, proof, browser(USER_ID)))
                .isInstanceOf(DomainBadRequestException.class);
        var expired = new ActorProof(USER_ID, MEMBERSHIP_ID, 4, proof.sessionHash(), NOW.minus(Duration.ofMinutes(5)));
        assertThatThrownBy(() -> service.requireProof(ORGANIZATION_ID, expired, request))
                .isInstanceOf(DomainBadRequestException.class);
        when(membership.getAuthorityVersion()).thenReturn(5L);
        assertThatThrownBy(() -> service.requireProof(ORGANIZATION_ID, proof, request))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void linkRejectsMissingStaleAndFutureAuthTimeButOrdinaryLoginDoesNotRequireIt() {
        var proof = new ActorProof(USER_ID, MEMBERSHIP_ID, 4, "session-proof", NOW);
        var missing = new JWTClaimsSet.Builder().build();
        service.requireFreshIdentity(missing, null);
        assertThatThrownBy(() -> service.requireFreshIdentity(missing, proof))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> service.requireFreshIdentity(idTokenAt(NOW.minusSeconds(31)), proof))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> service.requireFreshIdentity(idTokenAt(NOW.plusSeconds(31)), proof))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> service.requireFreshIdentity(
                new JWTClaimsSet.Builder().claim("auth_time", "not-a-date").build(), proof))
                .isInstanceOf(DomainBadRequestException.class);
        service.requireFreshIdentity(idTokenAt(NOW), proof);
    }

    private ActorProof startAndCaptureProof() {
        rollout.setOidcSelfLinkEnabled(true);
        service.start(ORGANIZATION_ID, HANDLE, "fixture-password", request);
        var proof = ArgumentCaptor.forClass(ActorProof.class);
        verify(transactions).startSelfLink(eq(HANDLE), eq(ORGANIZATION_ID), eq(REVISION), proof.capture());
        return proof.getValue();
    }

    private static JWTClaimsSet idTokenAt(Instant time) {
        return new JWTClaimsSet.Builder().claim("auth_time", Date.from(time)).build();
    }

    private static MockHttpServletRequest browser(String userId) {
        var principal = new PlatformPrincipal(userId, "Example User", null, null, "local", Set.of());
        var authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of());
        var request = new MockHttpServletRequest();
        request.getSession().setAttribute("platformPrincipal", principal);
        request.setUserPrincipal(authentication);
        return request;
    }
}
