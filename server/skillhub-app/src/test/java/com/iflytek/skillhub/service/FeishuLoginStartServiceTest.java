package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.feishu.FeishuConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.feishu.FeishuProtocolClient;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class FeishuLoginStartServiceTest {
    private final LoginConnectionRepository connections = mock(LoginConnectionRepository.class);
    private final LoginConnectionRevisionRepository revisions = mock(LoginConnectionRevisionRepository.class);
    private final OrganizationRepository organizations = mock(OrganizationRepository.class);
    private final com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService authorization =
            mock(com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService.class);
    private final EnterpriseIdentityRolloutProperties rollout = new EnterpriseIdentityRolloutProperties();
    private final FeishuProtocolClient protocol = mock(FeishuProtocolClient.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final FeishuLoginStartService service = new FeishuLoginStartService(
            connections, revisions, organizations, authorization, rollout, protocol, redis,
            new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule()));

    FeishuLoginStartServiceTest() {
        rollout.setOidcLoginEnabled(true);
        rollout.setOrganizationAllowlist(Set.of("org-1"));
        rollout.setOidcCallbackBaseUri("https://hub.example");
        rollout.setOidcSelfLinkEnabled(true);
        when(redis.opsForValue()).thenReturn(values);
    }

    @Test
    void startsAnOwnedTransactionForActiveFeishuConnection() {
        var now = Instant.parse("2026-12-10T00:00:00Z");
        var connection = LoginConnection.createOrganizationFeishu("org-1", "Feishu", "admin", now);
        var configuration = new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of(), null, null, null);
        var revision = LoginConnectionRevision.createFeishu(connection.getId(), 1, configuration, 1L, "admin", now);
        connection.recordSuccessfulTest(revision.getId(), now);
        connection.activate(revision.getId(), now);
        when(connections.findByPublicHandle(connection.getPublicHandle())).thenReturn(Optional.of(connection));
        when(revisions.findByConnectionIdAndId(connection.getId(), revision.getId())).thenReturn(Optional.of(revision));
        Organization organization = activeOrganization();
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(protocol.authorizationUri(eq(configuration), anyString(), anyString()))
                .thenReturn(URI.create("https://accounts.feishu.cn/open-apis/authen/v1/authorize?state=test"));

        var result = service.start(connection.getPublicHandle(), "/dashboard");

        assertThat(result.browserBinding()).hasSize(43);
        assertThat(result.authorizationUri().toString()).contains("accounts.feishu.cn");
        verify(values).set(anyString(), anyString(), eq(300L), eq(TimeUnit.SECONDS));
    }

    @Test
    void startsTrialForLatestRevisionOwnedByConnection() {
        var now = Instant.parse("2026-12-10T00:00:00Z");
        var connection = LoginConnection.createOrganizationFeishu("org-1", "Feishu", "admin", now);
        var configuration = new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of(), null, null, null);
        var revision = LoginConnectionRevision.createFeishu(connection.getId(), 1, configuration, 1L, "admin", now);
        when(connections.findByOrganizationIdAndId("org-1", connection.getId())).thenReturn(Optional.of(connection));
        when(revisions.findByConnectionIdAndId(connection.getId(), revision.getId())).thenReturn(Optional.of(revision));
        when(revisions.findFirstByConnectionIdOrderByRevisionDesc(connection.getId())).thenReturn(Optional.of(revision));
        Organization organization = activeOrganization();
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(protocol.authorizationUri(eq(configuration), anyString(), anyString()))
                .thenReturn(URI.create("https://accounts.feishu.cn/open-apis/authen/v1/authorize?state=trial"));

        var result = service.startTrial("org-1", connection.getId(), revision.getId(), "admin", "/dashboard");

        assertThat(result.publicHandle()).isEqualTo(connection.getPublicHandle());
        assertThat(result.authorizationUri().toString()).contains("accounts.feishu.cn");
        verify(authorization).requireAllowed(eq("org-1"), eq("admin"),
                eq(com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS));
    }

    @Test
    void startsAFeishuSelfLinkTransactionForAnActiveConnection() {
        var now = Instant.parse("2026-12-10T00:00:00Z");
        var connection = LoginConnection.createOrganizationFeishu("org-1", "Feishu", "admin", now);
        var configuration = new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of(), null, null, null);
        var revision = LoginConnectionRevision.createFeishu(connection.getId(), 1, configuration, 1L, "admin", now);
        connection.recordSuccessfulTest(revision.getId(), now);
        connection.activate(revision.getId(), now);
        when(connections.findByPublicHandle(connection.getPublicHandle())).thenReturn(Optional.of(connection));
        when(revisions.findByConnectionIdAndId(connection.getId(), revision.getId())).thenReturn(Optional.of(revision));
        when(protocol.authorizationUri(eq(configuration), anyString(), anyString()))
                .thenReturn(URI.create("https://accounts.feishu.cn/open-apis/authen/v1/authorize?state=self-link"));
        var proof = new OrganizationOidcSelfLinkService.ActorProof("user-1", "member-1", 1,
                "a".repeat(64), now);

        var result = service.startSelfLink(connection.getPublicHandle(), "org-1", revision.getId(), proof);

        assertThat(result.authorizationUri().toString()).contains("accounts.feishu.cn");
        verify(values).set(anyString(), anyString(), eq(300L), eq(TimeUnit.SECONDS));
    }

    @Test
    void rejectsUnknownOrWrongAdapterConnections() {
        when(connections.findByPublicHandle("missing")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.start("missing", null)).isInstanceOf(IllegalStateException.class);
        assertThat(service.supports("missing")).isFalse();
    }

    @Test
    void consumesOnlyMatchingStateAndBinding() {
        when(redis.execute(any(), anyList(), any())).thenReturn("\nnot-json");
        assertThatThrownBy(() -> service.consume("f" + "a".repeat(43), "b".repeat(43)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void invalidStateAndBindingAreRejectedBeforeRedis() {
        assertThatThrownBy(() -> service.consume("bad-state", "b".repeat(43)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.consume("f" + "a".repeat(43), "short"))
                .isInstanceOf(IllegalStateException.class);
        verify(redis, never()).execute(any(), anyList(), any());
    }

    @Test
    void redisWriteFailureFailsClosed() {
        var now = Instant.parse("2026-12-10T00:00:00Z");
        var connection = LoginConnection.createOrganizationFeishu("org-1", "Feishu", "admin", now);
        var configuration = new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of(), null, null, null);
        var revision = LoginConnectionRevision.createFeishu(connection.getId(), 1, configuration, 1L, "admin", now);
        connection.recordSuccessfulTest(revision.getId(), now);
        connection.activate(revision.getId(), now);
        when(connections.findByPublicHandle(connection.getPublicHandle())).thenReturn(Optional.of(connection));
        when(revisions.findByConnectionIdAndId(connection.getId(), revision.getId())).thenReturn(Optional.of(revision));
        Organization organization = activeOrganization();
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(protocol.authorizationUri(any(), anyString(), anyString()))
                .thenReturn(URI.create("https://accounts.feishu.cn/authorize?state=stored"));
        doThrow(new org.springframework.data.redis.RedisConnectionFailureException("down"))
                .when(values).set(anyString(), anyString(), eq(300L), eq(TimeUnit.SECONDS));

        assertThatThrownBy(() -> service.start(connection.getPublicHandle(), "/dashboard"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("feishu_login_unavailable");
    }

    private static Organization activeOrganization() {
        Organization organization = mock(Organization.class);
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        return organization;
    }
}
