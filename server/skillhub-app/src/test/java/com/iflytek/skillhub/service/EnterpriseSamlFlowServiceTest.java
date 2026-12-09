package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.connection.saml.SamlAccessProperties;
import com.iflytek.skillhub.auth.connection.saml.SamlConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.saml.SamlProtocolClient;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationService;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.service.EnterpriseSamlConnectionService.ActiveConnection;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Pending;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Purpose;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Ticket;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Transaction;
import com.iflytek.skillhub.service.SamlOriginalAccountProofService.Proof;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class EnterpriseSamlFlowServiceTest {
    static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");
    static final String ACS = "https://sp.test/portal/api/v1/auth/enterprise/saml/the-handle/acs";
    static final SamlConnectionConfiguration CONFIG = new SamlConnectionConfiguration("https://idp.test",
            "https://idp.test/sso", List.of("approved"), null, "public-sp-cert");
    static final ActiveConnection ACTIVE = new ActiveConnection("org", "target", "r1", "the-handle", "Company",
            CONFIG, NOW.minusSeconds(60), "https://sp.test/portal/sp", ACS);
    static final String SUBJECT = "employee-12345";
    final EnterpriseSamlConnectionService connections = mock(EnterpriseSamlConnectionService.class);
    final SamlProtocolClient protocol = mock(SamlProtocolClient.class);
    final SamlBrowserTransactionStore browser = mock(SamlBrowserTransactionStore.class);
    final SamlOriginalAccountProofService proofs = mock(SamlOriginalAccountProofService.class);
    final EnterpriseIdentityAssociationService associations = mock(EnterpriseIdentityAssociationService.class);
    final SamlLoginSessionService sessions = mock(SamlLoginSessionService.class);
    final OrganizationRepository orgs = mock(OrganizationRepository.class);
    final LoginConnectionRepository rows = mock(LoginConnectionRepository.class);
    final OrganizationMembershipRepository memberships = mock(OrganizationMembershipRepository.class);
    final ExternalIdentityRepository identities = mock(ExternalIdentityRepository.class);
    final AuditLogService audit = mock(AuditLogService.class);
    final RequestIdAccessor requests = mock(RequestIdAccessor.class);
    final MockHttpServletRequest request = new MockHttpServletRequest();
    final Ticket ticket = new Ticket("relay", "binding");
    EnterpriseSamlFlowService flow;

    @BeforeEach
    void setup() {
        flow = service(protocol);
        when(connections.requireActive("the-handle")).thenReturn(ACTIVE);
        when(connections.requireActive("org", "target")).thenReturn(ACTIVE);
        when(connections.requireTrial("org", "target", "r1", "admin")).thenReturn(ACTIVE);
        when(connections.coordinate(ACTIVE, SUBJECT)).thenReturn(new ExternalIdentityCoordinate(Optional.of("org"),
                "target", URI.create(CONFIG.issuer()), new SubjectRef(SubjectType.SAML, SUBJECT)));
        when(browser.ticket()).thenReturn(ticket);
    }

    private EnterpriseSamlFlowService service(SamlProtocolClient protocolClient) {
        var beans = new StaticListableBeanFactory();
        beans.addBean("association", associations);
        var settings = new SamlAccessProperties();
        settings.setPublicBaseUrl("https://sp.test/portal");
        return new EnterpriseSamlFlowService(connections, settings, protocolClient, browser, proofs,
                beans.getBeanProvider(EnterpriseIdentityAssociationService.class), sessions,
                rows, orgs, memberships, identities, audit, requests, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void eligibleMemberCanSeeRecoveryTargetWithoutAnyFreshProofMethod() {
        login(request, "employee");
        var member = mock(OrganizationMembership.class);
        when(member.getStatus()).thenReturn(OrganizationMembershipStatus.ACTIVE);
        when(memberships.findCurrentByOrganizationIdAndUserId("org", "employee")).thenReturn(Optional.of(member));
        when(connections.allowsOrganization("org")).thenReturn(true);
        var target = mock(LoginConnection.class);
        when(target.isSaml()).thenReturn(true);
        when(target.getId()).thenReturn("target");
        when(rows.findByOrganizationIdAndStatusOrderByDisplayNameAsc("org", LoginConnectionStatus.ACTIVE)).thenReturn(List.of(target));
        assertThat(flow.linkOptions("org", request)).singleElement().satisfies(option -> {
            assertThat(option.connectionId()).isEqualTo("target");
            assertThat(option.passwordAvailable()).isFalse();
            assertThat(option.oidcAvailable()).isFalse();
        });
        when(identities.existsByOrganizationIdAndUserIdAndConnectionId("org", "employee", "target")).thenReturn(true);
        assertThat(flow.linkOptions("org", request)).isEmpty();
        verifyNoInteractions(sessions, associations);
    }

    @Test
    void employeeLoginCarriesOnlyServerApprovedDestinationAndNeverUsesEmailAsAdmissionEvidence() {
        String destination = "/spaces/product/skills/private?tab=files";
        flow.startLogin("the-handle", destination, request);
        var captured = ArgumentCaptor.forClass(Transaction.class);
        verify(browser).start(eq(ticket), captured.capture());
        var state = captured.getValue();
        assertThat(state.purpose()).isEqualTo(Purpose.LOGIN);
        assertThat(state.acsUrl()).isEqualTo(ACS);
        assertThat(state.returnTo()).isEqualTo(destination);
        when(browser.confirmation("attempt", "binding")).thenReturn(new Pending(state, SUBJECT, "user@example.test", NOW));
        assertThat(flow.accept("attempt", "binding", request)).isEqualTo(destination);
        var assertion = ArgumentCaptor.forClass(IdentityAssertion.class);
        verify(sessions).login(eq(associations), eq(ACTIVE), assertion.capture(), eq("user@example.test"), any(), eq(request));
        assertThat(assertion.getValue().subject()).isEqualTo(new SubjectRef(SubjectType.SAML, SUBJECT));
        assertThat(assertion.getValue().email()).isEmpty();
        assertThat(assertion.getValue().attributes()).isEmpty();
    }

    @Test
    void trialRequiresInitiatingAdminSessionAndWritesOnlyTheDraftProbe() {
        var originalPrincipal = login(request, "admin");
        flow.startTrial("org", "target", "r1", "/dashboard/organizations?section=access", request);
        var captured = ArgumentCaptor.forClass(Transaction.class);
        verify(browser).start(eq(ticket), captured.capture());
        var pending = new Pending(captured.getValue(), SUBJECT, null, NOW);
        when(browser.confirmation("attempt", "binding")).thenReturn(pending);
        var other = new MockHttpServletRequest();
        login(other, "admin");
        assertThatThrownBy(() -> flow.accept("attempt", "binding", other)).isInstanceOf(DomainBadRequestException.class);
        verify(browser, never()).consume(anyString(), anyString());
        assertThat(flow.accept("attempt", "binding", request)).isEqualTo("/dashboard/organizations?section=access&samlTrial=passed");
        var summary = ArgumentCaptor.forClass(String.class);
        verify(connections).recordSuccessfulTrial(eq(ACTIVE), eq("admin"), summary.capture());
        assertThat(summary.getValue()).endsWith("2345").doesNotContain(SUBJECT);
        assertThat(request.getSession().getAttribute("platformPrincipal")).isSameAs(originalPrincipal);
        verifyNoInteractions(sessions, associations);
    }

    @Test
    void failedTrialCallbackRecordsAnAttemptWithoutChangingTheRevisionProbe() {
        var service = service(new SamlProtocolClient(Clock.fixed(NOW, ZoneOffset.UTC)));
        var state = state(Purpose.TRIAL, "admin", null);
        when(browser.transaction("relay", "binding")).thenReturn(state);
        when(requests.current()).thenReturn("callback-request");

        var result = service.callback("the-handle", "relay", "binding", "");

        assertThat(result.confirmation()).isNull();
        assertThat(result.destination()).endsWith("?samlTrial=failed");
        var detail = ArgumentCaptor.forClass(String.class);
        verify(audit).recordOrganizationLoginConnection(eq("admin"), eq("SAML_AUTHENTICATION_DENIED"), eq("org"),
                eq("target"), eq("callback-request"), eq(false), detail.capture());
        assertThat(detail.getValue()).contains("\"revisionId\":\"r1\"", "\"purpose\":\"TRIAL\"", "\"category\":\"INVALID_RESPONSE\"");
        verify(connections).requireTrial("org", "target", "r1", "admin");
        verifyNoMoreInteractions(connections);
        verifyNoInteractions(associations, sessions);
    }

    @Test
    void wrongHandleAndRevokedConnectionCannotConsumeTheStillBoundRequest() {
        var state = state(Purpose.LOGIN, null, null);
        when(browser.transaction("relay", "binding")).thenReturn(state);
        assertThatThrownBy(() -> flow.callback("another-handle", "relay", "binding", "response"))
                .isInstanceOf(DomainBadRequestException.class);
        var restored = new ActiveConnection("org", "target", "r1", "the-handle", "Company", CONFIG, NOW,
                ACTIVE.spEntityId(), ACS);
        when(connections.requireActive("org", "target")).thenReturn(restored);
        assertThatThrownBy(() -> flow.callback("the-handle", "relay", "binding", "response"))
                .isInstanceOf(DomainBadRequestException.class);
        verifyNoInteractions(protocol, associations, sessions);
        verify(browser, never()).validated(anyString(), anyString(), any(), any(), any());
    }

    @Test
    void previewRequiresTheOriginalSessionAndShowsOnlyAMaskedSubjectAndPlatformAccount() {
        login(request, "employee");
        var proof = passwordProof();
        var pending = new Pending(state(Purpose.SELF_LINK, "employee", proof), SUBJECT, "user@example.test", NOW);
        when(browser.confirmation("attempt", "binding")).thenReturn(pending);
        var org = mock(Organization.class);
        when(org.getDisplayName()).thenReturn("Example organization");
        when(orgs.findById("org")).thenReturn(Optional.of(org));
        var other = new MockHttpServletRequest();
        login(other, "employee");
        assertThatThrownBy(() -> flow.preview("attempt", "binding", other)).isInstanceOf(DomainBadRequestException.class);
        var preview = flow.preview("attempt", "binding", request);
        assertThat(preview.purpose()).isEqualTo(Purpose.SELF_LINK);
        assertThat(preview.organizationName()).isEqualTo("Example organization");
        assertThat(preview.connectionName()).isEqualTo("Company");
        assertThat(preview.currentAccountName()).isEqualTo("Display name");
        assertThat(preview.subjectSummary()).endsWith("2345").doesNotContain(SUBJECT, "user@example.test");
        verify(browser, never()).consume(anyString(), anyString());
        verifyNoInteractions(associations, sessions);
    }

    @Test
    void externalReturnAddressIsRemovedBeforeAnyRequestLeavesSkillHub() {
        flow.startLogin("the-handle", "https://elsewhere.example/account", request);
        var captured = ArgumentCaptor.forClass(Transaction.class);
        verify(browser).start(eq(ticket), captured.capture());
        assertThat(captured.getValue().returnTo()).startsWith("/").doesNotStartWith("//").doesNotContain("elsewhere");
    }

    @Test
    void selfLinkRechecksOriginalProofBeforeConsumptionAndInsideFinalAuthorityLock() {
        var original = login(request, "employee");
        var proof = passwordProof();
        var actor = proof.actor();
        var pending = new Pending(state(Purpose.SELF_LINK, "employee", proof), SUBJECT, null, NOW);
        when(browser.confirmation("attempt", "binding")).thenReturn(pending);
        doAnswer(call -> { call.<Runnable>getArgument(5).run(); return null; }).when(associations)
                .linkVerifiedActor(any(), eq("employee"), eq("member"), eq(4L), eq(actor.expiresAt()), any());
        doThrow(new DomainNotFoundException("changed")).when(connections).lockCurrent(ACTIVE);
        assertThatThrownBy(() -> flow.accept("attempt", "binding", request)).isInstanceOf(DomainNotFoundException.class);
        verify(proofs).requireCurrent(proof, "org", "target", "r1", request);
        assertThat(request.getSession().getAttribute("platformPrincipal")).isSameAs(original);
        verifyNoInteractions(sessions);
    }

    @Test
    void restoredMemberCannotReplaceLostOriginalProofAndCancelNeverWritesAnIdentity() {
        var original = login(request, "employee");
        var proof = passwordProof();
        var pending = new Pending(state(Purpose.SELF_LINK, "employee", proof), SUBJECT, null, NOW);
        when(browser.confirmation("attempt", "binding")).thenReturn(pending);
        doThrow(new DomainBadRequestException("changed")).when(proofs).requireCurrent(proof, "org", "target", "r1", request);
        assertThatThrownBy(() -> flow.accept("attempt", "binding", request)).isInstanceOf(DomainBadRequestException.class);
        verify(browser, never()).consume(anyString(), anyString());
        var login = new Pending(state(Purpose.LOGIN, "employee", null), SUBJECT, null, NOW);
        when(browser.confirmation("other", "binding")).thenReturn(login);
        assertThat(flow.cancel("other", "binding", request)).startsWith("/login?returnTo=");
        verify(browser).consume("other", "binding");
        verifyNoInteractions(associations, sessions);
        assertThat(request.getSession().getAttribute("platformPrincipal")).isSameAs(original);
    }

    @Test
    void redisFailureAtFinalConsentRetainsOriginalAccountAndSkipsAllWrites() {
        var original = login(request, "existing");
        var pending = new Pending(state(Purpose.LOGIN, "existing", null), SUBJECT, null, NOW);
        when(browser.confirmation("attempt", "binding")).thenReturn(pending);
        doThrow(new RedisConnectionFailureException("offline")).when(browser).consume("attempt", "binding");
        assertThatThrownBy(() -> flow.accept("attempt", "binding", request)).isInstanceOf(RedisConnectionFailureException.class);
        assertThat(request.getSession().getAttribute("platformPrincipal")).isSameAs(original);
        verifyNoInteractions(associations, sessions);
    }

    private Proof passwordProof() {
        var browserActor = OrganizationOidcSelfLinkService.requireBrowserActor(request);
        var actor = new OrganizationOidcSelfLinkService.ActorProof(browserActor.userId(), "member", 4,
                browserActor.sessionHash(), NOW);
        var binding = new SamlOriginalAccountProofService.Binding("org", "target", "r1", null, 1, actor);
        return new Proof(binding, SamlOriginalAccountProofService.Method.PASSWORD, null);
    }

    private Transaction state(Purpose purpose, String user, Proof proof) {
        return new Transaction(purpose, "org", "target", "r1", ACTIVE.publicHandle(), ACTIVE.revokedAt(), ACS,
                ACTIVE.spEntityId(), SamlBrowserTransactionStore.hash("approved"), "_request", "/private/skill",
                SamlBrowserTransactionStore.hash(request.getSession().getId()), user, proof);
    }

    private static PlatformPrincipal login(MockHttpServletRequest request, String user) {
        var principal = new PlatformPrincipal(user, "Display name", null, null, "local", Set.of());
        request.getSession().setAttribute("platformPrincipal", principal);
        request.setUserPrincipal(UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
        return principal;
    }
}
