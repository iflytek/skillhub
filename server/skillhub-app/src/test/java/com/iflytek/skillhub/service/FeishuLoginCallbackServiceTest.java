package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.auth.connection.feishu.FeishuConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.feishu.FeishuProtocolClient;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretReader;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.mockito.ArgumentCaptor;

class FeishuLoginCallbackServiceTest {
    private final FeishuLoginStartService transactions = mock(FeishuLoginStartService.class);
    private final LoginConnectionRepository connections = mock(LoginConnectionRepository.class);
    private final LoginConnectionRevisionRepository revisions = mock(LoginConnectionRevisionRepository.class);
    private final OrganizationRepository organizations = mock(OrganizationRepository.class);
    private final LoginConnectionSecretReader secrets = mock(LoginConnectionSecretReader.class);
    private final FeishuProtocolClient protocol = mock(FeishuProtocolClient.class);
    private final EnterpriseLoginConfirmationStore confirmations = mock(EnterpriseLoginConfirmationStore.class);
    private final com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties rollout =
            new com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties();
    private final Instant now = Instant.parse("2026-12-10T00:00:00Z");
    private final com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService authorization =
            mock(com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService.class);
    private final com.iflytek.skillhub.repository.LoginConnectionProbeRepository probes =
            mock(com.iflytek.skillhub.repository.LoginConnectionProbeRepository.class);
    private final com.iflytek.skillhub.observability.RequestIdAccessor requestIds =
            mock(com.iflytek.skillhub.observability.RequestIdAccessor.class);
    private final org.springframework.transaction.PlatformTransactionManager transactionManager =
            mock(org.springframework.transaction.PlatformTransactionManager.class);
    private final FeishuSelfLinkService selfLinks = mock(FeishuSelfLinkService.class);
    private final FeishuLoginCallbackService service = new FeishuLoginCallbackService(
            transactions, connections, revisions, organizations, secrets, protocol, confirmations, rollout,
            authorization, probes, requestIds, selfLinks, transactionManager, Clock.fixed(now, ZoneOffset.UTC));

    FeishuLoginCallbackServiceTest() {
        rollout.setOidcCallbackBaseUri("https://hub.example");
        when(transactionManager.getTransaction(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new org.springframework.transaction.support.SimpleTransactionStatus());
        when(confirmations.save(any())).thenReturn(new EnterpriseLoginConfirmationStore.Ticket("attempt", "binding"));
    }

    @Test
    void turnsVerifiedFeishuUserIntoPendingLogin() {
        var connection = LoginConnection.createOrganizationFeishu("org-1", "Feishu", "admin", now);
        var configuration = new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of("tenant-1"), null, null, null);
        var revision = LoginConnectionRevision.createFeishu(connection.getId(), 1, configuration, 7L, "admin", now);
        connection.recordSuccessfulTest(revision.getId(), now);
        connection.activate(revision.getId(), now);
        var transaction = new FeishuLoginStartService.Transaction("f" + "a".repeat(43), connection.getPublicHandle(),
                connection.getId(), "org-1", revision.getId(),
                "https://hub.example/api/v1/auth/enterprise/" + connection.getPublicHandle() + "/callback",
                "/dashboard");
        when(transactions.consume(transaction.state(), "b".repeat(43))).thenReturn(transaction);
        when(connections.findByPublicHandle(connection.getPublicHandle())).thenReturn(Optional.of(connection));
        Organization organization = activeOrganization();
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(revisions.findByConnectionIdAndId(connection.getId(), revision.getId())).thenReturn(Optional.of(revision));
        when(secrets.read("org-1", connection.getId(), 7L)).thenReturn(Optional.of("secret"));
        when(protocol.exchangeCode(configuration, "secret", "code", transaction.callbackUri())).thenReturn("token");
        when(protocol.userInfo(configuration, "token")).thenReturn(new FeishuProtocolClient.FeishuUser(
                "ou_12345678", "tenant-1", "user@example.com", "Alice", "https://avatar"));
        when(confirmations.save(any())).thenReturn(new EnterpriseLoginConfirmationStore.Ticket("attempt", "binding"));

        var ticket = service.prepare(connection.getPublicHandle(), transaction.state(), "code", "b".repeat(43));

        assertThat(ticket.attempt()).isEqualTo("attempt");
        ArgumentCaptor<EnterpriseLoginConfirmationStore.PendingLogin> saved =
                ArgumentCaptor.forClass(EnterpriseLoginConfirmationStore.PendingLogin.class);
        org.mockito.Mockito.verify(confirmations).save(saved.capture());
        var pending = saved.getValue();
        assertThat(pending.assertion().subject().type()).isEqualTo(SubjectType.FEISHU);
        assertThat(pending.assertion().subject().value()).isEqualTo("ou_12345678");
        assertThat(pending.assertion().organizationId()).contains("org-1");
        assertThat(pending.assertion().email()).isEmpty();
        assertThat(pending.accountName()).isEqualTo("Alice");
    }

    @Test
    void recordsMaskedSubjectAfterSuccessfulLiveTrial() {
        var connection = LoginConnection.createOrganizationFeishu("org-1", "Feishu", "admin", now);
        var configuration = new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of("tenant-1"), null, null, null);
        var revision = LoginConnectionRevision.createFeishu(connection.getId(), 1, configuration, 7L, "admin", now);
        var transaction = new FeishuLoginStartService.TrialTransaction("t" + "a".repeat(43),
                connection.getPublicHandle(), connection.getId(), "org-1", revision.getId(),
                "https://hub.example/api/v1/auth/enterprise/" + connection.getPublicHandle() + "/callback",
                "/dashboard/organizations", "admin");
        when(transactions.consumeTrial(transaction.state(), "b".repeat(43))).thenReturn(transaction);
        when(connections.findByOrganizationIdAndId("org-1", connection.getId())).thenReturn(Optional.of(connection));
        when(revisions.findByConnectionIdAndId(connection.getId(), revision.getId())).thenReturn(Optional.of(revision));
        when(secrets.read("org-1", connection.getId(), 7L)).thenReturn(Optional.of("secret"));
        when(protocol.exchangeCode(any(), any(), any(), any())).thenReturn("token");
        when(protocol.userInfo(configuration, "token")).thenReturn(new FeishuProtocolClient.FeishuUser(
                "ou_12345678", "tenant-1", null, "Alice", null));
        when(requestIds.current()).thenReturn("request-1");

        var result = service.completeTrial(connection.getPublicHandle(), transaction.state(), "code",
                "b".repeat(43), "admin");

        assertThat(result.returnTo()).isEqualTo("/dashboard/organizations");
        assertThat(result.maskedSubject()).isEqualTo("ou_1…5678");
        org.mockito.Mockito.verify(probes).record(eq("org-1"), eq(connection.getId()), eq(revision.getId()),
                eq("request-1"), any(), org.mockito.ArgumentMatchers.argThat(outcome ->
                        "SUCCEEDED".equals(outcome.status()) && "ou_1…5678".equals(outcome.maskedSubject())));
    }

    @Test
    void stagesASelfLinkPendingLoginWithTheActorProof() {
        var connection = LoginConnection.createOrganizationFeishu("org-1", "Feishu", "admin", now);
        var configuration = new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of("tenant-1"), null, null, null);
        var revision = LoginConnectionRevision.createFeishu(connection.getId(), 1, configuration, 7L, "admin", now);
        connection.recordSuccessfulTest(revision.getId(), now);
        connection.activate(revision.getId(), now);
        var proof = new OrganizationOidcSelfLinkService.ActorProof("user-1", "member-1", 1,
                "b".repeat(64), now);
        var transaction = new FeishuLoginStartService.SelfLinkTransaction("b" + "a".repeat(43),
                connection.getPublicHandle(), connection.getId(), "org-1", revision.getId(),
                "https://hub.example/api/v1/auth/enterprise/" + connection.getPublicHandle() + "/callback", proof);
        when(transactions.consumeSelfLink(transaction.state(), "b".repeat(43))).thenReturn(transaction);
        when(connections.findByPublicHandle(connection.getPublicHandle())).thenReturn(Optional.of(connection));
        Organization organization = activeOrganization();
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(revisions.findByConnectionIdAndId(connection.getId(), revision.getId())).thenReturn(Optional.of(revision));
        when(secrets.read("org-1", connection.getId(), 7L)).thenReturn(Optional.of("secret"));
        when(protocol.exchangeCode(configuration, "secret", "code", transaction.callbackUri())).thenReturn("token");
        when(protocol.userInfo(configuration, "token")).thenReturn(new FeishuProtocolClient.FeishuUser(
                "ou_12345678", "tenant-1", null, "Alice", null));
        when(confirmations.save(any())).thenReturn(new EnterpriseLoginConfirmationStore.Ticket("attempt", "binding"));

        service.prepareSelfLink(connection.getPublicHandle(), transaction.state(), "code", "b".repeat(43),
                new MockHttpServletRequest());

        var saved = org.mockito.ArgumentCaptor.forClass(EnterpriseLoginConfirmationStore.PendingLogin.class);
        org.mockito.Mockito.verify(confirmations).save(saved.capture());
        assertThat(saved.getValue().selfLink()).isNotNull();
        assertThat(saved.getValue().selfLink().userId()).isEqualTo("user-1");
        org.mockito.Mockito.verify(selfLinks).requireProof(eq("org-1"), eq(proof), any());
    }

    @Test
    void rejectsMissingOpenIdWithoutSavingAConfirmation() {
        var connection = LoginConnection.createOrganizationFeishu("org-1", "Feishu", "admin", now);
        var configuration = new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of("tenant-1"), null, null, null);
        var revision = LoginConnectionRevision.createFeishu(connection.getId(), 1, configuration, 7L, "admin", now);
        connection.recordSuccessfulTest(revision.getId(), now);
        connection.activate(revision.getId(), now);
        var transaction = new FeishuLoginStartService.Transaction("f" + "a".repeat(43), connection.getPublicHandle(),
                connection.getId(), "org-1", revision.getId(),
                "https://hub.example/api/v1/auth/enterprise/" + connection.getPublicHandle() + "/callback", "/");
        when(transactions.consume(any(), any())).thenReturn(transaction);
        when(connections.findByPublicHandle(connection.getPublicHandle())).thenReturn(Optional.of(connection));
        Organization organization = activeOrganization();
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(revisions.findByConnectionIdAndId(connection.getId(), revision.getId())).thenReturn(Optional.of(revision));
        when(secrets.read("org-1", connection.getId(), 7L)).thenReturn(Optional.of("secret"));
        when(protocol.exchangeCode(any(), any(), any(), any())).thenReturn("token");
        when(protocol.userInfo(configuration, "token")).thenReturn(new FeishuProtocolClient.FeishuUser(
                null, "tenant-1", null, "Alice", null));

        assertThatThrownBy(() -> service.prepare(connection.getPublicHandle(), transaction.state(), "code", "b".repeat(43)))
                .isInstanceOf(com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException.class);
        org.mockito.Mockito.verify(confirmations, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void rejectsTenantOutsideAllowedList() {
        var connection = LoginConnection.createOrganizationFeishu("org-1", "Feishu", "admin", now);
        var configuration = new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of("tenant-1"), null, null, null);
        var revision = LoginConnectionRevision.createFeishu(connection.getId(), 1, configuration, 7L, "admin", now);
        connection.recordSuccessfulTest(revision.getId(), now);
        connection.activate(revision.getId(), now);
        var transaction = new FeishuLoginStartService.Transaction("f" + "a".repeat(43), connection.getPublicHandle(),
                connection.getId(), "org-1", revision.getId(), "https://hub.example/callback", "/");
        when(transactions.consume(any(), any())).thenReturn(transaction);
        when(connections.findByPublicHandle(connection.getPublicHandle())).thenReturn(Optional.of(connection));
        Organization organization = activeOrganization();
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(revisions.findByConnectionIdAndId(connection.getId(), revision.getId())).thenReturn(Optional.of(revision));
        when(secrets.read("org-1", connection.getId(), 7L)).thenReturn(Optional.of("secret"));
        when(protocol.exchangeCode(any(), any(), any(), any())).thenReturn("token");
        when(protocol.userInfo(configuration, "token")).thenReturn(new FeishuProtocolClient.FeishuUser(
                "ou_12345678", "tenant-2", null, "Alice", null));

        assertThatThrownBy(() -> service.prepare(connection.getPublicHandle(), transaction.state(), "code", "b".repeat(43)))
                .isInstanceOf(com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException.class);
        org.mockito.Mockito.verify(confirmations, org.mockito.Mockito.never()).save(any());
    }

    private static Organization activeOrganization() {
        Organization organization = mock(Organization.class);
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        return organization;
    }
}
