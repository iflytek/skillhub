package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.iflytek.skillhub.auth.connection.oidc.OidcConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.oidc.OidcLoginProtocolClient;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretReader;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociation;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationException;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationFailure;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationService;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.Assurance;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.federation.core.IdentityCorrelationStage;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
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
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.PendingLogin;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.Ticket;
import com.iflytek.skillhub.service.OrganizationOidcSelfLinkService.ActorProof;
import com.nimbusds.jwt.JWTClaimsSet;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;

class EnterpriseLoginCallbackServiceTest {
    private static final Ticket TICKET = new Ticket("attempt-1", "confirmation-binding-1");
    private static final EnterpriseIdentityAssociation ASSOCIATION = new EnterpriseIdentityAssociation(
            "external-1", "user-1", "membership-1", IdentityCorrelationStage.EXACT_BINDING, false);

    private final EnterpriseLoginStartService transactions = mock(EnterpriseLoginStartService.class);
    private final EnterpriseLoginConfirmationStore confirmations = mock(EnterpriseLoginConfirmationStore.class);
    private final LoginConnectionRepository connections = mock(LoginConnectionRepository.class);
    private final LoginConnectionRevisionRepository revisions = mock(LoginConnectionRevisionRepository.class);
    private final OrganizationRepository organizations = mock(OrganizationRepository.class);
    private final OrganizationMembershipRepository memberships = mock(OrganizationMembershipRepository.class);
    private final LoginConnectionSecretReader secrets = mock(LoginConnectionSecretReader.class);
    private final OidcLoginProtocolClient oidc = mock(OidcLoginProtocolClient.class);
    private final EnterpriseIdentityAssociationService associations = mock(EnterpriseIdentityAssociationService.class);
    private final ObjectProvider<EnterpriseIdentityAssociationService> associationProvider = mock(ObjectProvider.class);
    private final UserAccountRepository accounts = mock(UserAccountRepository.class);
    private final UserRoleBindingRepository roles = mock(UserRoleBindingRepository.class);
    private final PlatformSessionService sessions = mock(PlatformSessionService.class);
    private final IdentitySessionOriginService origins = mock(IdentitySessionOriginService.class);
    private final OrganizationOidcSelfLinkService selfLinks = mock(OrganizationOidcSelfLinkService.class);
    private final EnterpriseIdentityRolloutProperties rollout = new EnterpriseIdentityRolloutProperties();
    private final DingTalkLoginAudit dingtalkAudit = mock(DingTalkLoginAudit.class);
    private final IdentityCoreActivation activation = mock(IdentityCoreActivation.class);
    private final LoginConnection connection = mock(LoginConnection.class);
    private final LoginConnectionRevision revision = mock(LoginConnectionRevision.class);
    private final Organization organization = mock(Organization.class);
    private final OrganizationMembership membership = mock(OrganizationMembership.class);
    private EnterpriseLoginCallbackService service;
    private EnterpriseLoginStartService.EnterpriseLoginTransaction transaction;

    @BeforeEach
    void setUp() throws Exception {
        rollout.setOidcLoginEnabled(true);
        rollout.setOidcCallbackBaseUri("https://skillhub.example.test");
        rollout.setOrganizationAllowlist(Set.of("org-1"));
        transaction = new EnterpriseLoginStartService.EnterpriseLoginTransaction(
                "state-1234567890123456789012345678901234567890123", "handle-1", "connection-1",
                "org-1", "revision-1", "nonce-1", "verifier-1", "binding-1234567890123456789012345678901234567890123",
                "https://skillhub.example.test/api/v1/auth/enterprise/handle-1/callback", "/dashboard", null, null);
        when(transactions.consume(anyString(), anyString())).thenReturn(transaction);
        when(connections.findByPublicHandle("handle-1")).thenReturn(Optional.of(connection));
        when(connections.findByOrganizationIdAndIdForRead("org-1", "connection-1")).thenReturn(Optional.of(connection));
        when(connection.getPublicHandle()).thenReturn("handle-1");
        when(connection.getId()).thenReturn("connection-1");
        when(connection.getOrganizationId()).thenReturn("org-1");
        when(connection.getAdapterKey()).thenReturn(LoginConnection.OIDC_ADAPTER_KEY);
        when(connection.getStatus()).thenReturn(LoginConnectionStatus.ACTIVE);
        when(connection.getActiveRevisionId()).thenReturn("revision-1");
        when(revisions.findById("revision-1")).thenReturn(Optional.of(revision));
        when(revision.getConfiguration()).thenReturn(new OidcConnectionConfiguration("https://idp.example.test", "client-1"));
        when(revision.getSecretBindingVersion()).thenReturn(1L);
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(organizations.findByIdForUpdate("org-1")).thenReturn(Optional.of(organization));
        when(organization.getId()).thenReturn("org-1");
        when(organization.getDisplayName()).thenReturn("Example Organization");
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        when(memberships.findByOrganizationIdAndId("org-1", "membership-1")).thenReturn(Optional.of(membership));
        when(membership.getId()).thenReturn("membership-1");
        when(membership.getUserId()).thenReturn("user-1");
        when(membership.getStatus()).thenReturn(OrganizationMembershipStatus.ACTIVE);
        when(secrets.read("org-1", "connection-1", 1L)).thenReturn(Optional.of("client-secret"));
        when(oidc.metadata(any())).thenReturn(new OidcLoginProtocolClient.ProviderMetadata(
                URI.create("https://idp.example.test/authorize"), URI.create("https://idp.example.test/token"),
                URI.create("https://idp.example.test/jwks"), null));
        when(oidc.exchangeCode(any(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new OidcLoginProtocolClient.TokenResponse("access-token", "id-token"));
        when(oidc.verifyIdToken(anyString(), any(), anyString(), anyString(), anyString()))
                .thenReturn(new JWTClaimsSet.Builder().issuer("https://idp.example.test").subject("subject-1")
                        .audience("client-1").expirationTime(java.util.Date.from(Instant.now().plusSeconds(300)))
                        .claim("nonce", "nonce-1").build());
        when(oidc.userInfo(any(), anyString())).thenReturn(JsonNodeFactory.instance.objectNode());
        when(associationProvider.getIfAvailable()).thenReturn(associations);
        when(associations.associateWithAuthorityCheck(any(), any(), any())).thenAnswer(invocation -> {
            invocation.getArgument(2, Runnable.class).run();
            return ASSOCIATION;
        });
        UserAccount account = new UserAccount("user-1", "User", "user@example.com", null);
        when(accounts.findById("user-1")).thenReturn(Optional.of(account));
        when(confirmations.save(any())).thenReturn(TICKET);
        when(activation.modeFor(any())).thenReturn(IdentityCoreMode.ACTIVE);
        service = new EnterpriseLoginCallbackService(transactions, confirmations, connections, revisions, organizations,
                memberships, rollout, secrets, oidc, associationProvider, accounts, roles, sessions, origins, selfLinks,
                mock(FeishuSelfLinkService.class), mock(WorkplaceLoginService.class),
                mock(DingTalkSelfLinkService.class), dingtalkAudit, activation,
                mock(PlatformTransactionManager.class));
    }

    @Test
    void validCallbackStagesIdentityWithoutAssociatingOrLoggingIn() {
        stubUserInfoWithAccountName();

        assertThat(prepare()).isEqualTo(TICKET);

        ArgumentCaptor<PendingLogin> captor = ArgumentCaptor.forClass(PendingLogin.class);
        verify(confirmations).save(captor.capture());
        assertThat(captor.getValue().accountName()).isEqualTo("alice");
        assertThat(captor.getValue().assertion().subject().value()).isEqualTo("subject-1");
        assertThat(captor.getValue().returnTo()).isEqualTo("/dashboard");
        verifyNoInteractions(associations, sessions, origins);
    }

    @Test
    void confirmationShowsOrganizationAndVerifiedLabelWithoutConsumingOrAssociating() {
        stubUserInfoWithAccountName();
        PendingLogin pending = pendingLogin();
        when(confirmations.read(TICKET.attempt(), TICKET.binding())).thenReturn(pending);

        var result = service.confirmation(TICKET.attempt(), TICKET.binding(), new MockHttpServletRequest());

        assertThat(result.organizationName()).isEqualTo("Example Organization");
        assertThat(result.accountName()).isEqualTo("alice");
        verify(confirmations, never()).consume(anyString(), anyString());
        verifyNoInteractions(associations, sessions, origins);
    }

    @Test
    void explicitConfirmationAssociatesIdentityAndRecordsSessionOrigin() {
        stubConsumedPendingLogin();
        HttpServletRequest request = new MockHttpServletRequest();

        assertThat(service.confirm(TICKET.attempt(), TICKET.binding(), request)).isEqualTo("/dashboard");

        verify(associations).associateWithAuthorityCheck(any(), any(), any());
        var lockOrder = inOrder(organizations, connections);
        lockOrder.verify(organizations).findByIdForUpdate("org-1");
        lockOrder.verify(connections).findByOrganizationIdAndIdForRead("org-1", "connection-1");
        verify(sessions).establishSession(any(PlatformPrincipal.class), any(HttpServletRequest.class), ArgumentMatchers.eq(true));
        verify(origins).record(anyString(), ArgumentMatchers.eq("user-1"), ArgumentMatchers.eq(organization),
                ArgumentMatchers.eq(membership), ArgumentMatchers.eq("connection-1"),
                ArgumentMatchers.eq("revision-1"), any(EnterpriseIdentityAssociation.class));
    }

    @Test
    void feishuConfirmationPassesAdapterGateAndRecordsFeishuOrigin() {
        stubConsumedPendingLogin();
        when(connection.getAdapterKey()).thenReturn(LoginConnection.FEISHU_ADAPTER_KEY);
        when(connection.isFeishu()).thenReturn(true);

        assertThat(service.confirm(TICKET.attempt(), TICKET.binding(), new MockHttpServletRequest()))
                .isEqualTo("/dashboard");

        verify(origins).recordFeishu(anyString(), ArgumentMatchers.eq("user-1"), ArgumentMatchers.eq(organization),
                ArgumentMatchers.eq(membership), ArgumentMatchers.eq("connection-1"),
                ArgumentMatchers.eq("revision-1"), any(EnterpriseIdentityAssociation.class));
        verify(origins, never()).record(anyString(), anyString(), any(), any(), anyString(), anyString(), any());
    }

    @Test
    void failedSessionEstablishmentDoesNotRecordALogin() {
        stubConsumedPendingLogin();
        var request = new MockHttpServletRequest();
        request.getSession();
        doThrow(new IllegalStateException("session establishment failed"))
                .when(sessions).establishSession(any(PlatformPrincipal.class), ArgumentMatchers.eq(request),
                        ArgumentMatchers.eq(true));

        assertThatThrownBy(() -> service.confirm(TICKET.attempt(), TICKET.binding(), request))
                .isInstanceOf(IllegalStateException.class);

        assertThat(request.getSession(false)).isNull();
        verifyNoInteractions(origins);
    }

    @Test
    void callbackRejectsWhenConnectionRevisionWasRotated() {
        when(connection.getActiveRevisionId()).thenReturn("revision-2");

        assertThatThrownBy(this::prepare).isInstanceOf(DomainBadRequestException.class);
        verify(oidc, never()).exchangeCode(any(), anyString(), anyString(), anyString(), anyString(), anyString());
        verifyNoInteractions(confirmations, associations, sessions, origins);
    }

    @Test
    void confirmationCannotUseAConnectionRevisionThatChangedAfterCallback() {
        stubConsumedPendingLogin();
        when(connection.getActiveRevisionId()).thenReturn("revision-2");

        assertThatThrownBy(() -> service.confirm(TICKET.attempt(), TICKET.binding(), new MockHttpServletRequest()))
                .isInstanceOf(DomainBadRequestException.class);

        verifyNoInteractions(associations, sessions, origins);
    }

    @Test
    void confirmationRejectsTheChangedRevisionWhenAssociationAcquiresItsLocks() {
        stubConsumedPendingLogin();
        LoginConnection rotated = mock(LoginConnection.class);
        when(rotated.getPublicHandle()).thenReturn("handle-1");
        when(rotated.getStatus()).thenReturn(LoginConnectionStatus.ACTIVE);
        when(rotated.getActiveRevisionId()).thenReturn("revision-2");
        when(connections.findByOrganizationIdAndIdForRead("org-1", "connection-1")).thenReturn(Optional.of(rotated));

        assertThatThrownBy(() -> service.confirm(TICKET.attempt(), TICKET.binding(), new MockHttpServletRequest()))
                .isInstanceOf(DomainBadRequestException.class);

        verifyNoInteractions(accounts, sessions, origins);
    }

    @Test
    void confirmationDoesNotEstablishSessionAfterRevisionChangesWhenAssociationReleasesItsLocks() {
        stubConsumedPendingLogin();
        doAnswer(invocation -> {
            invocation.getArgument(2, Runnable.class).run();
            when(connection.getActiveRevisionId()).thenReturn("revision-2");
            return ASSOCIATION;
        }).when(associations).associateWithAuthorityCheck(any(), any(), any());

        assertThatThrownBy(() -> service.confirm(TICKET.attempt(), TICKET.binding(), new MockHttpServletRequest()))
                .isInstanceOf(DomainBadRequestException.class);

        verifyNoInteractions(sessions, origins);
    }

    @Test
    void confirmationDoesNotEstablishSessionAfterOrganizationChangesWhenAssociationReleasesItsLocks() {
        stubConsumedPendingLogin();
        doAnswer(invocation -> {
            invocation.getArgument(2, Runnable.class).run();
            when(organizations.findById("org-1")).thenReturn(Optional.empty());
            return ASSOCIATION;
        }).when(associations).associateWithAuthorityCheck(any(), any(), any());

        assertThatThrownBy(() -> service.confirm(TICKET.attempt(), TICKET.binding(), new MockHttpServletRequest()))
                .isInstanceOf(DomainBadRequestException.class);

        verifyNoInteractions(sessions, origins);
    }

    @Test
    void confirmationFailsAfterRolloutDisabledAndAfterGrantRevoked() {
        stubConsumedPendingLogin();
        rollout.setOidcLoginEnabled(false);
        assertThatThrownBy(() -> service.confirm(TICKET.attempt(), TICKET.binding(), new MockHttpServletRequest()))
                .isInstanceOf(DomainBadRequestException.class);
        verifyNoInteractions(associations);

        rollout.setOidcLoginEnabled(true);
        doThrow(new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH))
                .when(associations).associateWithAuthorityCheck(any(), any(), any());

        assertThatThrownBy(() -> service.confirm(TICKET.attempt(), TICKET.binding(), new MockHttpServletRequest()))
                .isInstanceOf(DomainBadRequestException.class);
        verify(associations).associateWithAuthorityCheck(any(), any(), any());
        verifyNoInteractions(sessions, origins);
    }

    @Test
    void cancellingConsumesOnlyThePendingAttempt() {
        stubConsumedPendingLogin();

        assertThat(service.cancel(TICKET.attempt(), TICKET.binding(), new MockHttpServletRequest())).isEqualTo("/login?returnTo=%2Fdashboard");
        verify(confirmations).consume(TICKET.attempt(), TICKET.binding());
        verifyNoInteractions(associations, sessions, origins);
    }

    @Test
    void switchingConsumesOnlyThePendingAttemptAndStartsAFreshLoginForTheSameTarget() {
        stubConsumedPendingLogin();

        assertThat(service.switchAccount(TICKET.attempt(), TICKET.binding(), new MockHttpServletRequest())).isEqualTo(
                "/api/v1/auth/enterprise/handle-1/start?reauthenticate=true&returnTo=%2Fdashboard");
        verify(confirmations).consume(TICKET.attempt(), TICKET.binding());
        verifyNoInteractions(associations, sessions, origins);
    }

    @Test
    void callbackDoesNotUseAnOpaqueSubjectAsAVisibleAccountName() {
        assertThat(pendingLogin().accountName()).isNull();
    }

    @Test
    void callbackFallsBackToALaterLabelAfterRedactionOrControlCharacterRemoval() {
        when(oidc.verifyIdToken(anyString(), any(), anyString(), anyString(), anyString()))
                .thenReturn(new JWTClaimsSet.Builder().subject("subject-1").claim("preferred_username", "subject-1")
                        .claim("name", "Alice Example").build());
        when(oidc.userInfo(any(), anyString())).thenReturn(JsonNodeFactory.instance.objectNode()
                .put("sub", "subject-1")
                .put("preferred_username", "\u202E"));

        assertThat(pendingLogin().accountName()).isEqualTo("Alice Example");
    }

    @Test
    void callbackRejectsProfileWithMissingOrMismatchedSubject() {
        var userInfo = JsonNodeFactory.instance.objectNode().put("name", "Alice");
        when(oidc.userInfo(any(), anyString())).thenReturn(userInfo);
        assertThatThrownBy(this::prepare).isInstanceOf(DomainBadRequestException.class);

        userInfo.put("sub", "different-subject");
        assertThatThrownBy(this::prepare).isInstanceOf(DomainBadRequestException.class);
        verifyNoInteractions(confirmations, associations, sessions, origins);
    }

    @Test
    void confirmedSelfLinkUsesOnlyTheActorBindingAndPreservesTheExistingSession() {
        var proof = new ActorProof("user-1", "membership-1", 4L, "session-proof", Instant.now());
        var pending = pendingLogin();
        pending = new PendingLogin(pending.publicHandle(), pending.revisionId(), pending.returnTo(),
                pending.assertion(), pending.accountName(), proof);
        var request = new MockHttpServletRequest();
        when(confirmations.read(TICKET.attempt(), TICKET.binding())).thenReturn(pending);
        when(confirmations.consume(TICKET.attempt(), TICKET.binding())).thenReturn(pending);
        when(connections.lockByOrganizationIdAndId("org-1", "connection-1")).thenReturn(Optional.of(connection));
        doAnswer(invocation -> {
            invocation.getArgument(5, Runnable.class).run();
            return null;
        }).when(associations).linkVerifiedActor(any(), eq("user-1"), eq("membership-1"),
                eq(4L), eq(proof.issuedAt().plusSeconds(300)), any());

        assertThat(service.confirm(TICKET.attempt(), TICKET.binding(), request))
                .isEqualTo("/dashboard/organizations?oidcLink=linked");

        verify(associations).linkVerifiedActor(same(pending.assertion()), eq("user-1"), eq("membership-1"),
                eq(4L), eq(proof.issuedAt().plusSeconds(300)), any());
        verify(associations, never()).associateWithAuthorityCheck(any(), any(), any());
        var lockOrder = inOrder(organizations, connections);
        lockOrder.verify(organizations).findByIdForUpdate("org-1");
        lockOrder.verify(connections).lockByOrganizationIdAndId("org-1", "connection-1");
        verify(connections, never()).findByOrganizationIdAndIdForRead(anyString(), anyString());
        verify(selfLinks, org.mockito.Mockito.times(2)).requireProof("org-1", proof, request);
        verifyNoInteractions(accounts, sessions, origins);
        assertThat(request.getSession(false)).isNull();
    }

    @Test
    void selfLinkRejectedByFinalMembershipCheckDoesNotFallBackToLogin() {
        var proof = new ActorProof("user-1", "membership-1", 4L, "session-proof", Instant.now());
        var login = pendingLogin();
        var pending = new PendingLogin(login.publicHandle(), login.revisionId(), login.returnTo(),
                login.assertion(), login.accountName(), proof);
        when(confirmations.read(TICKET.attempt(), TICKET.binding())).thenReturn(pending);
        when(confirmations.consume(TICKET.attempt(), TICKET.binding())).thenReturn(pending);
        doThrow(new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE))
                .when(associations).linkVerifiedActor(same(pending.assertion()), eq("user-1"), eq("membership-1"),
                        eq(4L), eq(proof.expiresAt()), any());

        assertThatThrownBy(() -> service.confirm(TICKET.attempt(), TICKET.binding(), new MockHttpServletRequest()))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessage("error.auth.enterprise.linkUnavailable");
        verify(associations, never()).associateWithAuthorityCheck(any(), any(), any());
        verifyNoInteractions(sessions, origins);
    }

    @Test
    void selfLinkWithMissingMatchingBrowserProofStopsBeforeExchangingTheCode() {
        var proof = new ActorProof("user-1", "membership-1", 4L, "session-proof", Instant.now());
        var linkTransaction = new EnterpriseLoginStartService.EnterpriseLoginTransaction(transaction.state(),
                transaction.publicHandle(), transaction.connectionId(), transaction.organizationId(),
                transaction.revisionId(), transaction.nonce(), transaction.codeVerifier(), transaction.browserBinding(),
                transaction.redirectUri(), transaction.returnTo(), proof, null);
        when(transactions.consume(transaction.state(), transaction.browserBinding())).thenReturn(linkTransaction);
        doThrow(OrganizationOidcSelfLinkService.unavailable()).when(selfLinks).requireProof(eq("org-1"), same(proof), any());

        assertThatThrownBy(this::prepare).isInstanceOf(EnterpriseLoginCallbackService.SelfLinkCallbackRejected.class);
        verify(oidc, never()).exchangeCode(any(), anyString(), anyString(), anyString(), anyString(), anyString());
        verifyNoInteractions(confirmations, associations, sessions);
    }

    @Test
    void wrongPlatformSessionCannotConsumeThePendingSelfLink() {
        var proof = new ActorProof("user-1", "membership-1", 4L, "session-proof", Instant.now());
        var pending = pendingLogin();
        pending = new PendingLogin(pending.publicHandle(), pending.revisionId(), pending.returnTo(),
                pending.assertion(), pending.accountName(), proof);
        when(confirmations.read(TICKET.attempt(), TICKET.binding())).thenReturn(pending);
        var request = new MockHttpServletRequest();
        doThrow(OrganizationOidcSelfLinkService.unavailable()).when(selfLinks).requireProof("org-1", proof, request);

        assertThatThrownBy(() -> service.confirm(TICKET.attempt(), TICKET.binding(), request))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> service.switchAccount(TICKET.attempt(), TICKET.binding(), request))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> service.cancel(TICKET.attempt(), TICKET.binding(), request))
                .isInstanceOf(DomainBadRequestException.class);
        verify(confirmations, never()).consume(anyString(), anyString());
        verifyNoInteractions(associations, sessions, origins);
    }

    @Test
    void selfLinkSwitchAndCancelDiscardTheAttemptAndReturnToTheMemberArea() {
        var proof = new ActorProof("user-1", "membership-1", 4L, "session-proof", Instant.now());
        var pending = pendingLogin();
        pending = new PendingLogin(pending.publicHandle(), pending.revisionId(), pending.returnTo(),
                pending.assertion(), pending.accountName(), proof);
        when(confirmations.read(TICKET.attempt(), TICKET.binding())).thenReturn(pending);
        when(confirmations.consume(TICKET.attempt(), TICKET.binding())).thenReturn(pending);
        var request = new MockHttpServletRequest();

        assertThat(service.switchAccount(TICKET.attempt(), TICKET.binding(), request))
                .isEqualTo("/dashboard/organizations?oidcLink=restart");
        assertThat(service.cancel(TICKET.attempt(), TICKET.binding(), request))
                .isEqualTo("/dashboard/organizations");
        verifyNoInteractions(associations, sessions, origins);
    }

    private Ticket prepare() {
        return service.prepare("handle-1", transaction.state(), "code-1", transaction.browserBinding(), new MockHttpServletRequest());
    }

    private PendingLogin pendingLogin() {
        prepare();
        ArgumentCaptor<PendingLogin> captor = ArgumentCaptor.forClass(PendingLogin.class);
        verify(confirmations).save(captor.capture());
        return captor.getValue();
    }

    private void stubConsumedPendingLogin() {
        PendingLogin pending = pendingLogin();
        when(confirmations.read(TICKET.attempt(), TICKET.binding())).thenReturn(pending);
        when(confirmations.consume(TICKET.attempt(), TICKET.binding())).thenReturn(pending);
    }

    private IdentityAssertion dingTalkAssertion() {
        return new IdentityAssertion(Optional.of("org-1"), "connection-1",
                URI.create("https://api.dingtalk.com/apps/dingaaaaaaaa"),
                new SubjectRef(SubjectType.DINGTALK, "union-12345678"),
                Optional.empty(), Optional.of("Alice"), Optional.of("Alice"), Optional.of("https://avatar"),
                Set.of(new Assurance("dingtalk.user_access_token")), Instant.now(), Map.of());
    }

    @Test
    void dingTalkSelfLinkSuccessAndRejectionAreAudited() {
        var proof = new ActorProof("user-1", "membership-1", 4L, "session-proof", Instant.now());
        var pending = new PendingLogin("handle-1", "revision-1", "/dashboard", dingTalkAssertion(), "Alice", proof);
        when(connection.getAdapterKey()).thenReturn(LoginConnection.DINGTALK_ADAPTER_KEY);
        when(connection.isDingtalk()).thenReturn(true);
        when(confirmations.read(TICKET.attempt(), TICKET.binding())).thenReturn(pending);
        when(confirmations.consume(TICKET.attempt(), TICKET.binding())).thenReturn(pending);
        when(connections.lockByOrganizationIdAndId("org-1", "connection-1")).thenReturn(Optional.of(connection));
        doAnswer(invocation -> {
            invocation.getArgument(5, Runnable.class).run();
            return null;
        }).when(associations).linkVerifiedActor(any(), eq("user-1"), eq("membership-1"),
                eq(4L), eq(proof.expiresAt()), any());

        assertThat(service.confirm(TICKET.attempt(), TICKET.binding(), new MockHttpServletRequest()))
                .isEqualTo("/dashboard/organizations?dingtalkLink=linked");
        verify(dingtalkAudit).linkSucceeded("user-1", "org-1", "connection-1", "revision-1", "union-12345678");

        doThrow(new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.MEMBERSHIP_UNAVAILABLE))
                .when(associations).linkVerifiedActor(any(), eq("user-1"), eq("membership-1"),
                        eq(4L), eq(proof.expiresAt()), any());
        assertThatThrownBy(() -> service.confirm(TICKET.attempt(), TICKET.binding(), new MockHttpServletRequest()))
                .isInstanceOf(DomainBadRequestException.class);
        verify(dingtalkAudit).linkRejected("user-1", "org-1", "connection-1", "revision-1",
                "MEMBERSHIP_UNAVAILABLE");
    }

    @Test
    void dingTalkLoginRejectionIsAudited() {
        var pending = new PendingLogin("handle-1", "revision-1", "/dashboard", dingTalkAssertion(), "Alice", null);
        when(connection.getAdapterKey()).thenReturn(LoginConnection.DINGTALK_ADAPTER_KEY);
        when(connection.isDingtalk()).thenReturn(true);
        when(confirmations.read(TICKET.attempt(), TICKET.binding())).thenReturn(pending);
        when(confirmations.consume(TICKET.attempt(), TICKET.binding())).thenReturn(pending);
        doThrow(new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.NO_SAFE_MATCH))
                .when(associations).associateWithAuthorityCheck(any(), any(), any());

        assertThatThrownBy(() -> service.confirm(TICKET.attempt(), TICKET.binding(), new MockHttpServletRequest()))
                .isInstanceOf(DomainBadRequestException.class);
        verify(dingtalkAudit).loginRejected((String) null, "org-1", "connection-1", "revision-1", "NO_SAFE_MATCH");
    }

    private void stubUserInfoWithAccountName() {
        when(oidc.userInfo(any(), anyString())).thenReturn(JsonNodeFactory.instance.objectNode()
                .put("sub", "subject-1")
                .put("preferred_username", "alice"));
    }
}
