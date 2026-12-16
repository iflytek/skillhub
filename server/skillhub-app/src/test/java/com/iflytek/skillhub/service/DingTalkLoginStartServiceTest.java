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
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkProtocolClient;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class DingTalkLoginStartServiceTest {
    private static final String APP_KEY = "dingaaaaaaaa";
    private final LoginConnectionRepository connections = mock(LoginConnectionRepository.class);
    private final LoginConnectionRevisionRepository revisions = mock(LoginConnectionRevisionRepository.class);
    private final OrganizationRepository organizations = mock(OrganizationRepository.class);
    private final OrganizationAuthorizationService authorization = mock(OrganizationAuthorizationService.class);
    private final EnterpriseIdentityRolloutProperties rollout = new EnterpriseIdentityRolloutProperties();
    private final DingTalkProtocolClient protocol = mock(DingTalkProtocolClient.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final IdentityCoreActivation activation = mock(IdentityCoreActivation.class);
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final DingTalkLoginStartService service = new DingTalkLoginStartService(
            connections, revisions, organizations, authorization, rollout, protocol, redis, mapper, activation);

    DingTalkLoginStartServiceTest() {
        rollout.setOidcLoginEnabled(true);
        rollout.setOrganizationAllowlist(Set.of("org-1"));
        rollout.setOidcCallbackBaseUri("https://hub.example");
        rollout.setOidcSelfLinkEnabled(true);
        when(redis.opsForValue()).thenReturn(values);
        when(activation.modeFor(Optional.of("org-1"))).thenReturn(IdentityCoreMode.ACTIVE);
    }

    @Test
    void startsAnOwnedTransactionWithOfficialAuthorizationParameters() {
        var fixture = activeFixture();
        when(connections.findByPublicHandle(fixture.connection().getPublicHandle()))
                .thenReturn(Optional.of(fixture.connection()));
        when(revisions.findByConnectionIdAndId(fixture.connection().getId(), fixture.revision().getId()))
                .thenReturn(Optional.of(fixture.revision()));
        when(protocol.authorizationUri(eq(fixture.configuration()), anyString(), anyString()))
                .thenAnswer(invocation -> URI.create("https://login.dingtalk.com/oauth2/auth?state="
                        + invocation.getArgument(2)));

        var result = service.start(fixture.connection().getPublicHandle(), "/dashboard");

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
        verify(values).set(key.capture(), value.capture(), eq(300L), eq(TimeUnit.SECONDS));
        assertThat(key.getValue()).startsWith("skillhub:enterprise:dingtalk:transaction:g");
        assertThat(value.getValue()).startsWith(result.browserBinding() + "\n");
        assertThat(result.browserBinding()).hasSize(43);
        assertThat(result.authorizationUri().toString()).contains("state=g");
        verify(protocol).authorizationUri(eq(fixture.configuration()), eq(
                "https://hub.example/api/v1/auth/enterprise/" + fixture.connection().getPublicHandle() + "/callback"), anyString());
    }

    @Test
    void rejectsInactiveIdentityCoreAndDisabledRollout() {
        var fixture = activeFixture();
        when(connections.findByPublicHandle(fixture.connection().getPublicHandle()))
                .thenReturn(Optional.of(fixture.connection()));
        when(revisions.findByConnectionIdAndId(fixture.connection().getId(), fixture.revision().getId()))
                .thenReturn(Optional.of(fixture.revision()));
        when(activation.modeFor(Optional.of("org-1"))).thenReturn(IdentityCoreMode.LEGACY);

        assertThatThrownBy(() -> service.start(fixture.connection().getPublicHandle(), "/dashboard"))
                .isInstanceOf(IllegalStateException.class).hasMessage("dingtalk_login_unavailable");
        verify(protocol, never()).authorizationUri(any(), anyString(), anyString());
        when(activation.modeFor(Optional.of("org-1"))).thenReturn(IdentityCoreMode.ACTIVE);
        rollout.setOidcLoginEnabled(false);
        assertThatThrownBy(() -> service.start(fixture.connection().getPublicHandle(), "/dashboard"))
                .isInstanceOf(IllegalStateException.class).hasMessage("dingtalk_login_unavailable");
    }

    @Test
    void startsSelfLinkAndTrialTransactionsWithDistinctPurposes() {
        var fixture = activeFixture();
        when(connections.findByPublicHandle(fixture.connection().getPublicHandle()))
                .thenReturn(Optional.of(fixture.connection()));
        when(revisions.findByConnectionIdAndId(fixture.connection().getId(), fixture.revision().getId()))
                .thenReturn(Optional.of(fixture.revision()));
        when(protocol.authorizationUri(eq(fixture.configuration()), anyString(), anyString()))
                .thenAnswer(invocation -> URI.create("https://login.dingtalk.com/oauth2/auth?state="
                        + invocation.getArgument(2)));
        var proof = new OrganizationOidcSelfLinkService.ActorProof("user-1", "member-1", 1,
                "b".repeat(64), Instant.parse("2026-12-10T00:00:00Z"));

        service.startSelfLink(fixture.connection().getPublicHandle(), "org-1", fixture.revision().getId(), proof);

        ArgumentCaptor<String> selfKey = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> selfValue = ArgumentCaptor.forClass(String.class);
        verify(values).set(selfKey.capture(), selfValue.capture(), eq(300L), eq(TimeUnit.SECONDS));
        assertThat(selfKey.getValue()).startsWith("skillhub:enterprise:dingtalk:self-link:h");
        assertThat(selfValue.getValue()).contains("selfLink");

        var draft = draftFixture();
        when(connections.findByOrganizationIdAndId("org-1", draft.connection().getId()))
                .thenReturn(Optional.of(draft.connection()));
        when(revisions.findByConnectionIdAndId(draft.connection().getId(), draft.revision().getId()))
                .thenReturn(Optional.of(draft.revision()));
        when(revisions.findFirstByConnectionIdOrderByRevisionDesc(draft.connection().getId()))
                .thenReturn(Optional.of(draft.revision()));
        when(protocol.authorizationUri(eq(draft.configuration()), anyString(), anyString()))
                .thenReturn(URI.create("https://login.dingtalk.com/oauth2/auth?state=trial"));

        var trial = service.startTrial("org-1", draft.connection().getId(), draft.revision().getId(),
                "admin", "/dashboard/organizations");

        verify(authorization).requireAllowed(eq("org-1"), eq("admin"),
                eq(com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS));
        ArgumentCaptor<String> trialKey = ArgumentCaptor.forClass(String.class);
        verify(values, org.mockito.Mockito.atLeastOnce()).set(trialKey.capture(), anyString(), eq(300L), eq(TimeUnit.SECONDS));
        assertThat(trialKey.getAllValues()).anyMatch(key -> key.startsWith("skillhub:enterprise:dingtalk:trial:p"));
        assertThat(trial.publicHandle()).isEqualTo(draft.connection().getPublicHandle());
    }

    @Test
    void consumesOnlyMatchingStateAndBinding() throws Exception {
        String state = "g" + "a".repeat(43);
        String binding = "b".repeat(43);
        var transaction = new DingTalkLoginStartService.Transaction(state, "handle", "connection", "org-1",
                "revision", "https://hub.example/callback", "/dashboard");
        when(redis.execute(any(), anyList(), any())).thenReturn(mapper.writeValueAsString(transaction));

        var consumed = service.consume(state, binding);

        assertThat(consumed.revisionId()).isEqualTo("revision");
        assertThat(DingTalkLoginStartService.isDingtalkState(state)).isTrue();
        assertThat(DingTalkLoginStartService.isSelfLinkState("h" + "a".repeat(43))).isTrue();
        assertThat(DingTalkLoginStartService.isTrialState("p" + "a".repeat(43))).isTrue();
        assertThatThrownBy(() -> service.consume("bad-state", binding))
                .isInstanceOf(IllegalStateException.class).hasMessage("dingtalk_login_unavailable");
        verify(redis, org.mockito.Mockito.times(1)).execute(any(), anyList(), any());
    }

    @Test
    void invalidStateAndBindingAreRejectedBeforeRedisAndRedisFailureFailsClosed() {
        assertThatThrownBy(() -> service.consume("bad", "b".repeat(43)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.consume("g" + "a".repeat(43), "short"))
                .isInstanceOf(IllegalStateException.class);
        verify(redis, never()).execute(any(), anyList(), any());

        var fixture = activeFixture();
        when(connections.findByPublicHandle(fixture.connection().getPublicHandle()))
                .thenReturn(Optional.of(fixture.connection()));
        when(revisions.findByConnectionIdAndId(fixture.connection().getId(), fixture.revision().getId()))
                .thenReturn(Optional.of(fixture.revision()));
        when(protocol.authorizationUri(any(), anyString(), anyString()))
                .thenReturn(URI.create("https://login.dingtalk.com/oauth2/auth?state=stored"));
        doThrow(new RedisConnectionFailureException("down"))
                .when(values).set(anyString(), anyString(), eq(300L), eq(TimeUnit.SECONDS));
        assertThatThrownBy(() -> service.start(fixture.connection().getPublicHandle(), "/dashboard"))
                .isInstanceOf(IllegalStateException.class).hasMessage("dingtalk_login_unavailable");
    }

    private Fixture activeFixture() {
        var fixture = draftFixture();
        fixture.connection().recordSuccessfulTest(fixture.revision().getId(), fixture.now());
        fixture.connection().activate(fixture.revision().getId(), fixture.now());
        return fixture;
    }

    private Fixture draftFixture() {
        var now = Instant.parse("2026-12-10T00:00:00Z");
        var connection = LoginConnection.createOrganizationDingTalk("org-1", "DingTalk", "admin", now);
        var configuration = new DingTalkConnectionConfiguration(APP_KEY, null, null, null, null, null);
        var revision = LoginConnectionRevision.createDingTalk(connection.getId(), 1, configuration, 1L, "admin", now);
        Organization organization = activeOrganization();
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        return new Fixture(now, connection, revision, configuration);
    }

    private static Organization activeOrganization() {
        Organization organization = mock(Organization.class);
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        return organization;
    }

    private record Fixture(Instant now, LoginConnection connection, LoginConnectionRevision revision,
                           DingTalkConnectionConfiguration configuration) {
    }
}
