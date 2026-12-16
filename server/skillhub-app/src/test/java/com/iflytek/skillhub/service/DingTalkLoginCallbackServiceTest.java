package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkProtocolClient;
import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkProtocolException;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretReader;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class DingTalkLoginCallbackServiceTest {
    private static final String APP_KEY = "dingaaaaaaaa";
    private final DingTalkLoginStartService transactions = mock(DingTalkLoginStartService.class);
    private final LoginConnectionRepository connections = mock(LoginConnectionRepository.class);
    private final LoginConnectionRevisionRepository revisions = mock(LoginConnectionRevisionRepository.class);
    private final OrganizationRepository organizations = mock(OrganizationRepository.class);
    private final LoginConnectionSecretReader secrets = mock(LoginConnectionSecretReader.class);
    private final DingTalkProtocolClient protocol = mock(DingTalkProtocolClient.class);
    private final EnterpriseLoginConfirmationStore confirmations = mock(EnterpriseLoginConfirmationStore.class);
    private final EnterpriseIdentityRolloutProperties rollout = new EnterpriseIdentityRolloutProperties();
    private final IdentityCoreActivation activation = mock(IdentityCoreActivation.class);
    private final OrganizationAuthorizationService authorization = mock(OrganizationAuthorizationService.class);
    private final LoginConnectionProbeRepository probes = mock(LoginConnectionProbeRepository.class);
    private final RequestIdAccessor requestIds = mock(RequestIdAccessor.class);
    private final DingTalkSelfLinkService selfLinks = mock(DingTalkSelfLinkService.class);
    private final DingTalkLoginAudit audit = mock(DingTalkLoginAudit.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final Instant now = Instant.parse("2026-12-10T00:00:00Z");
    private final DingTalkLoginCallbackService service = new DingTalkLoginCallbackService(
            transactions, connections, revisions, organizations, secrets, protocol, confirmations, rollout, activation,
            authorization, probes, requestIds, selfLinks, audit, transactionManager, Clock.fixed(now, ZoneOffset.UTC));
    private final DingTalkConnectionConfiguration configuration = new DingTalkConnectionConfiguration(
            APP_KEY, null, null, null, null, null);

    @BeforeEach
    void setUp() {
        rollout.setOidcLoginEnabled(true);
        rollout.setOidcCallbackBaseUri("https://hub.example");
        rollout.setOrganizationAllowlist(Set.of("org-1"));
        when(activation.modeFor(Optional.of("org-1"))).thenReturn(IdentityCoreMode.ACTIVE);
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(confirmations.save(any())).thenReturn(new EnterpriseLoginConfirmationStore.Ticket("attempt", "binding"));
        when(requestIds.current()).thenReturn("request-1");
    }

    @Test
    void turnsVerifiedDingTalkUserIntoPendingLoginWithEnterpriseMembershipAndUnionIdSubject() {
        Fixture fixture = activeFixture();
        var transaction = new DingTalkLoginStartService.Transaction("g" + "a".repeat(43),
                fixture.connection().getPublicHandle(), fixture.connection().getId(), "org-1", fixture.revision().getId(),
                callbackUri(fixture.connection()), "/dashboard");
        stubTransaction(fixture, transaction);
        when(protocol.exchangeCode(configuration, "secret", "code-123")).thenReturn("user-token");
        when(protocol.userInfo(configuration, "user-token"))
                .thenReturn(new DingTalkProtocolClient.DingTalkUser("union-12345678", "Alice", "https://avatar"));

        var ticket = service.prepare(fixture.connection().getPublicHandle(), transaction.state(), "code-123",
                "b".repeat(43));

        assertThat(ticket.attempt()).isEqualTo("attempt");
        verify(protocol).verifyEnterpriseMember(eq(configuration), eq("secret"), eq("union-12345678"),
                anyString());
        ArgumentCaptor<EnterpriseLoginConfirmationStore.PendingLogin> saved =
                ArgumentCaptor.forClass(EnterpriseLoginConfirmationStore.PendingLogin.class);
        verify(confirmations).save(saved.capture());
        var pending = saved.getValue();
        assertThat(pending.assertion().subject().type()).isEqualTo(SubjectType.DINGTALK);
        assertThat(pending.assertion().subject().value()).isEqualTo("union-12345678");
        assertThat(pending.assertion().issuer()).hasToString("https://api.dingtalk.com/apps/" + APP_KEY);
        assertThat(pending.assertion().email()).isEmpty();
        assertThat(pending.assertion().assurance()).extracting(assurance -> assurance.value())
                .containsExactly("dingtalk.user_access_token");
        assertThat(pending.assertion().displayName()).contains("Alice");
        assertThat(pending.assertion().avatarUrl()).contains("https://avatar");
        assertThat(pending.accountName()).isEqualTo("Alice");
    }

    @Test
    void rejectsMissingUnionIdAndNonEnterpriseMembersWithoutSavingConfirmation() {
        Fixture fixture = activeFixture();
        var transaction = new DingTalkLoginStartService.Transaction("g" + "a".repeat(43),
                fixture.connection().getPublicHandle(), fixture.connection().getId(), "org-1", fixture.revision().getId(),
                callbackUri(fixture.connection()), "/dashboard");
        stubTransaction(fixture, transaction);
        when(protocol.exchangeCode(configuration, "secret", "code-123")).thenReturn("user-token");
        when(protocol.userInfo(configuration, "user-token"))
                .thenReturn(new DingTalkProtocolClient.DingTalkUser(null, "NoUnion", null));

        assertThatThrownBy(() -> service.prepare(fixture.connection().getPublicHandle(), transaction.state(),
                "code-123", "b".repeat(43)))
                .isInstanceOf(DomainBadRequestException.class);
        verify(confirmations, never()).save(any());
        verify(protocol, never()).verifyEnterpriseMember(any(), any(), any(), any());

        when(protocol.userInfo(configuration, "user-token"))
                .thenReturn(new DingTalkProtocolClient.DingTalkUser("external-12345678", "External", null));
        doThrow(new DingTalkProtocolException("dingtalk_not_enterprise_member"))
                .when(protocol).verifyEnterpriseMember(eq(configuration), eq("secret"), eq("external-12345678"), any());

        assertThatThrownBy(() -> service.prepare(fixture.connection().getPublicHandle(), transaction.state(),
                "code-123", "b".repeat(43)))
                .isInstanceOf(DomainBadRequestException.class);
        verify(confirmations, never()).save(any());
        verify(audit, org.mockito.Mockito.times(2)).loginRejected(isNull(), eq("org-1"),
                eq(fixture.connection().getId()), eq(fixture.revision().getId()), anyString());
    }

    @Test
    void stagesSelfLinkPendingLoginAfterActorProof() {
        Fixture fixture = activeFixture();
        var proof = new OrganizationOidcSelfLinkService.ActorProof("user-1", "member-1", 1,
                "b".repeat(64), now);
        var transaction = new DingTalkLoginStartService.SelfLinkTransaction("h" + "a".repeat(43),
                fixture.connection().getPublicHandle(), fixture.connection().getId(), "org-1", fixture.revision().getId(),
                callbackUri(fixture.connection()), proof);
        stubTransaction(fixture, transaction);
        when(transactions.consumeSelfLink(transaction.state(), "b".repeat(43))).thenReturn(transaction);
        when(protocol.exchangeCode(configuration, "secret", "code-123")).thenReturn("user-token");
        when(protocol.userInfo(configuration, "user-token"))
                .thenReturn(new DingTalkProtocolClient.DingTalkUser("union-12345678", "Alice", null));

        service.prepareSelfLink(fixture.connection().getPublicHandle(), transaction.state(), "code-123",
                "b".repeat(43), new MockHttpServletRequest());

        verify(selfLinks).requireProof(eq("org-1"), eq(proof), any());
        ArgumentCaptor<EnterpriseLoginConfirmationStore.PendingLogin> saved =
                ArgumentCaptor.forClass(EnterpriseLoginConfirmationStore.PendingLogin.class);
        verify(confirmations).save(saved.capture());
        assertThat(saved.getValue().selfLink()).isEqualTo(proof);
    }

    @Test
    void recordsMaskedSubjectAfterTrialAndFailureWithoutLeakingSecrets() {
        Fixture fixture = draftFixture();
        var trial = new DingTalkLoginStartService.TrialTransaction("p" + "a".repeat(43),
                fixture.connection().getPublicHandle(), fixture.connection().getId(), "org-1", fixture.revision().getId(),
                callbackUri(fixture.connection()), "/dashboard/organizations", "admin");
        when(transactions.consumeTrial(trial.state(), "b".repeat(43))).thenReturn(trial);
        Organization organization = activeOrganization();
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(connections.findByOrganizationIdAndId("org-1", fixture.connection().getId()))
                .thenReturn(Optional.of(fixture.connection()));
        when(revisions.findByConnectionIdAndId(fixture.connection().getId(), fixture.revision().getId()))
                .thenReturn(Optional.of(fixture.revision()));
        when(secrets.read("org-1", fixture.connection().getId(), 7L)).thenReturn(Optional.of("secret"));
        when(protocol.exchangeCode(configuration, "secret", "code-123")).thenReturn("user-token");
        when(protocol.userInfo(configuration, "user-token"))
                .thenReturn(new DingTalkProtocolClient.DingTalkUser("union-12345678", "Alice", null));

        var result = service.completeTrial(fixture.connection().getPublicHandle(), trial.state(), "code-123",
                "b".repeat(43), "admin");

        assertThat(result.returnTo()).isEqualTo("/dashboard/organizations");
        assertThat(result.maskedSubject()).isEqualTo("unio…5678");
        assertThat(fixture.connection().getLastTestedRevisionId()).isEqualTo(fixture.revision().getId());
        verify(probes).record(eq("org-1"), eq(fixture.connection().getId()), eq(fixture.revision().getId()),
                eq("request-1"), any(), org.mockito.ArgumentMatchers.argThat(outcome ->
                        "SUCCEEDED".equals(outcome.status()) && "unio…5678".equals(outcome.maskedSubject())));
        verify(audit).trialCompleted(eq("admin"), eq("org-1"), eq(fixture.connection().getId()),
                eq(fixture.revision().getId()), eq(true), eq("success"), eq("unio…5678"));

        var failed = draftFixture();
        var failedTrial = new DingTalkLoginStartService.TrialTransaction("p" + "c".repeat(43),
                failed.connection().getPublicHandle(), failed.connection().getId(), "org-1", failed.revision().getId(),
                callbackUri(failed.connection()), "/dashboard/organizations", "admin");
        when(transactions.consumeTrial(failedTrial.state(), "b".repeat(43))).thenReturn(failedTrial);
        when(connections.findByOrganizationIdAndId("org-1", failed.connection().getId()))
                .thenReturn(Optional.of(failed.connection()));
        when(revisions.findByConnectionIdAndId(failed.connection().getId(), failed.revision().getId()))
                .thenReturn(Optional.of(failed.revision()));
        when(secrets.read("org-1", failed.connection().getId(), 7L)).thenReturn(Optional.of("secret"));
        when(protocol.exchangeCode(configuration, "secret", "code-123")).thenReturn("user-token");
        when(protocol.userInfo(configuration, "user-token"))
                .thenReturn(new DingTalkProtocolClient.DingTalkUser("union-12345678", "Alice", null));
        doThrow(new DingTalkProtocolException("dingtalk_not_enterprise_member"))
                .when(protocol).verifyEnterpriseMember(eq(configuration), eq("secret"), eq("union-12345678"), any());

        assertThatThrownBy(() -> service.completeTrial(failed.connection().getPublicHandle(), failedTrial.state(),
                "code-123", "b".repeat(43), "admin"))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessage("error.auth.enterprise.confirmationUnavailable");
        assertThat(failed.connection().getLastTestedRevisionId()).isNull();
        verify(probes).record(eq("org-1"), eq(failed.connection().getId()), eq(failed.revision().getId()),
                eq("request-1"), any(), org.mockito.ArgumentMatchers.argThat(outcome ->
                        "FAILED".equals(outcome.status())
                                && "DINGTALK_NOT_ENTERPRISE_MEMBER".equals(outcome.failureReason())));
        verify(audit).trialCompleted(eq("admin"), eq("org-1"), eq(failed.connection().getId()),
                eq(failed.revision().getId()), eq(false), eq("DINGTALK_NOT_ENTERPRISE_MEMBER"), isNull());
    }

    private void stubTransaction(Fixture fixture, DingTalkLoginStartService.Transaction transaction) {
        when(transactions.consume(transaction.state(), "b".repeat(43))).thenReturn(transaction);
        when(connections.findByPublicHandle(fixture.connection().getPublicHandle()))
                .thenReturn(Optional.of(fixture.connection()));
        when(revisions.findByConnectionIdAndId(fixture.connection().getId(), fixture.revision().getId()))
                .thenReturn(Optional.of(fixture.revision()));
        Organization organization = activeOrganization();
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(secrets.read("org-1", fixture.connection().getId(), 7L)).thenReturn(Optional.of("secret"));
    }

    private void stubTransaction(Fixture fixture, DingTalkLoginStartService.SelfLinkTransaction transaction) {
        when(transactions.consumeSelfLink(transaction.state(), "b".repeat(43))).thenReturn(transaction);
        when(connections.findByPublicHandle(fixture.connection().getPublicHandle()))
                .thenReturn(Optional.of(fixture.connection()));
        when(revisions.findByConnectionIdAndId(fixture.connection().getId(), fixture.revision().getId()))
                .thenReturn(Optional.of(fixture.revision()));
        Organization organization = activeOrganization();
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(secrets.read("org-1", fixture.connection().getId(), 7L)).thenReturn(Optional.of("secret"));
    }

    private Fixture activeFixture() {
        var fixture = draftFixture();
        fixture.connection().recordSuccessfulTest(fixture.revision().getId(), now);
        fixture.connection().activate(fixture.revision().getId(), now);
        return fixture;
    }

    private Fixture draftFixture() {
        var connection = LoginConnection.createOrganizationDingTalk("org-1", "DingTalk", "admin", now);
        var revision = LoginConnectionRevision.createDingTalk(connection.getId(), 1, configuration, 7L, "admin", now);
        return new Fixture(connection, revision);
    }

    private static String callbackUri(LoginConnection connection) {
        return "https://hub.example/api/v1/auth/enterprise/" + connection.getPublicHandle() + "/callback";
    }

    private static Organization activeOrganization() {
        Organization organization = mock(Organization.class);
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        return organization;
    }

    private record Fixture(LoginConnection connection, LoginConnectionRevision revision) {
    }
}
