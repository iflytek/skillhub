package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.oidc.OidcConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.oidc.OidcLoginProtocolClient;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.service.OrganizationOidcSelfLinkService.ActorProof;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;

class EnterpriseLoginStartServiceTest {
    private final LoginConnectionRepository connections = mock(LoginConnectionRepository.class);
    private final LoginConnectionRevisionRepository revisions = mock(LoginConnectionRevisionRepository.class);
    private final OrganizationRepository organizations = mock(OrganizationRepository.class);
    private final OidcLoginProtocolClient oidc = mock(OidcLoginProtocolClient.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final EnterpriseIdentityRolloutProperties rollout = new EnterpriseIdentityRolloutProperties();
    private EnterpriseLoginStartService service;
    private LoginConnection connection;
    private LoginConnectionRevision revision;
    private OidcConnectionConfiguration configuration;

    @BeforeEach
    void setUp() {
        rollout.setOidcLoginEnabled(true);
        rollout.setOidcCallbackBaseUri("https://skillhub.example.test");
        rollout.setOrganizationAllowlist(java.util.Set.of("org-1"));
        connection = mock(LoginConnection.class);
        revision = mock(LoginConnectionRevision.class);
        configuration = new OidcConnectionConfiguration("https://idp.example.test", "client-1");
        when(connections.findByPublicHandle("conn-public")).thenReturn(Optional.of(connection));
        when(connection.getAdapterKey()).thenReturn(LoginConnection.OIDC_ADAPTER_KEY);
        when(connection.getStatus()).thenReturn(LoginConnectionStatus.ACTIVE);
        when(connection.getPublicHandle()).thenReturn("conn-public");
        when(connection.getId()).thenReturn("conn-1");
        when(connection.getOrganizationId()).thenReturn("org-1");
        when(connection.getActiveRevisionId()).thenReturn("rev-1");
        when(revisions.findById("rev-1")).thenReturn(Optional.of(revision));
        when(revision.getId()).thenReturn("rev-1");
        when(revision.getConfiguration()).thenReturn(configuration);
        when(revision.getSecretBindingVersion()).thenReturn(1L);
        Organization organization = mock(Organization.class);
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(oidc.metadata(configuration)).thenReturn(new OidcLoginProtocolClient.ProviderMetadata(
                URI.create("https://idp.example.test/authorize"),
                URI.create("https://idp.example.test/token"),
                URI.create("https://idp.example.test/jwks"), null));
        when(redis.opsForValue()).thenReturn(values);
        service = new EnterpriseLoginStartService(connections, revisions, organizations, rollout,
                oidc, new ObjectMapper().findAndRegisterModules(), redis);
    }

    @Test
    void startCreatesBoundTransactionAndPkceAuthorization() {
        EnterpriseLoginStartService.StartResult result = service.start("conn-public", "/dashboard?tab=members", false);

        assertThat(result.authorizationUri().toString())
                .startsWith("https://idp.example.test/authorize?")
                .contains("response_type=code")
                .contains("client_id=client-1")
                .contains("redirect_uri=https%3A%2F%2Fskillhub.example.test%2Fapi%2Fv1%2Fauth%2Fenterprise%2Fconn-public%2Fcallback")
                .contains("code_challenge_method=S256")
                .contains("state=").contains("nonce=").contains("code_challenge=")
                .doesNotContain("prompt=", "max_age=");
        assertThat(result.transaction().returnTo()).isEqualTo("/dashboard?tab=members");
        assertThat(result.transaction().browserBinding()).isEqualTo(result.browserBinding());
        verify(values).set(any(), any(), eq(300L), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://outside.example.test", "/%2foutside.example.test", "/x/%2e%2e/login",
            "/portal/login/organization-confirmation", "/skills/acme/shared?%73tate=opaque", "/skills/acme/shared#ticket=opaque"})
    void excludesUnsafeDestinationsFromTheOidcTransaction(String target) {
        rollout.setOidcCallbackBaseUri("https://skillhub.example.test/portal");

        assertThat(service.start("conn-public", target, false).transaction().returnTo()).isEqualTo("/");
    }

    @Test
    void switchAccountUsesFreshStateNonceAndPkceAndRequestsReauthentication() {
        var original = service.start("conn-public", "/dashboard?tab=members", false);
        var switched = service.start("conn-public", original.transaction().returnTo(), true);

        assertThat(switched.authorizationUri().getQuery()).contains("prompt=login");
        assertThat(switched.transaction().returnTo()).isEqualTo("/dashboard?tab=members");
        assertThat(switched.transaction().state()).isNotEqualTo(original.transaction().state());
        assertThat(switched.transaction().nonce()).isNotEqualTo(original.transaction().nonce());
        assertThat(switched.transaction().codeVerifier()).isNotEqualTo(original.transaction().codeVerifier());
        assertThat(switched.browserBinding()).isNotEqualTo(original.browserBinding());
    }

    @Test
    void selfLinkRetainsTheActorAndRequiresFreshIdentityProviderAuthentication() {
        var proof = new ActorProof("user-1", "membership-1", 4L, "session-proof",
                Instant.parse("2026-11-30T10:40:00Z"));

        var result = service.startSelfLink("conn-public", "org-1", "rev-1", proof);

        assertThat(result.authorizationUri().getQuery()).contains("prompt=login", "max_age=0");
        assertThat(result.transaction().selfLink()).isEqualTo(proof);
        String state = result.transaction().state();
        assertThat(state).matches("s[A-Za-z0-9_-]{43}");
        verify(values).set(eq("skillhub:enterprise:oidc:self-link:tx:" + state), any(), eq(300L), any());
        verify(values, never()).set(eq("skillhub:enterprise:oidc:tx:" + state), any(), eq(300L), any());
        assertThat(result.transaction().returnTo()).isEqualTo("/dashboard/organizations");
    }

    @Test
    void consumesEachStateFromItsOwnNamespaceAndRejectsTheWrongRecordPurpose() throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules();
        String state = "s" + "a".repeat(43);
        String binding = "c".repeat(43);
        var wrongPurpose = new EnterpriseLoginStartService.EnterpriseLoginTransaction(state, "conn-public",
                "conn-1", "org-1", "rev-1", "nonce", "verifier", binding, "https://skillhub.example.test", "/", null, null);
        when(redis.execute(any(DefaultRedisScript.class),
                eq(List.of("skillhub:enterprise:oidc:self-link:tx:" + state)), eq(binding)))
                .thenReturn(mapper.writeValueAsString(wrongPurpose));

        assertThatThrownBy(() -> service.consume(state, binding)).isInstanceOf(IllegalStateException.class);
        verify(redis, never()).execute(any(DefaultRedisScript.class),
                eq(List.of("skillhub:enterprise:oidc:tx:" + state)), eq(binding));

        String ordinaryStateStartingWithS = "s" + "b".repeat(42);
        var ordinary = new EnterpriseLoginStartService.EnterpriseLoginTransaction(ordinaryStateStartingWithS,
                "conn-public", "conn-1", "org-1", "rev-1", "nonce", "verifier", binding,
                "https://skillhub.example.test", "/", null, null);
        when(redis.execute(any(DefaultRedisScript.class),
                eq(List.of("skillhub:enterprise:oidc:tx:" + ordinaryStateStartingWithS)), eq(binding)))
                .thenReturn(mapper.writeValueAsString(ordinary));
        assertThat(service.consume(ordinaryStateStartingWithS, binding)).isEqualTo(ordinary);
    }

    @Test
    void selfLinkRejectsTheConnectionIfItsRevisionOrOrganizationChangedAfterPasswordVerification() {
        var proof = new ActorProof("user-1", "membership-1", 4L, "session-proof", Instant.now());

        assertThatThrownBy(() -> service.startSelfLink("conn-public", "org-1", "previous-revision", proof))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> service.startSelfLink("conn-public", "org-2", "rev-1", proof))
                .isInstanceOf(DomainBadRequestException.class);
        org.mockito.Mockito.verifyNoInteractions(revisions);
    }

    @Test
    void startDropsExternalReturnTo() {
        EnterpriseLoginStartService.StartResult result = service.start("conn-public", "https://example.invalid", false);

        assertThat(result.transaction().returnTo()).isEqualTo("/");
    }

    @Test
    void ldapHandleCannotStartAnOidcRedirect() {
        when(connection.getAdapterKey()).thenReturn(LoginConnection.LDAP_ADAPTER_KEY);

        assertThatThrownBy(() -> service.start("conn-public", "/dashboard", false))
                .isInstanceOf(IllegalStateException.class);
        org.mockito.Mockito.verifyNoInteractions(revisions, oidc);
    }

    @Test
    void disabledRolloutDoesNotReadConnection() {
        rollout.setOidcLoginEnabled(false);

        assertThatThrownBy(() -> service.start("conn-public", "/", false))
                .isInstanceOf(IllegalStateException.class);
        org.mockito.Mockito.verifyNoInteractions(connections);
    }

    @Test
    void suspendedOrganizationCannotStartLoginUsingAnActiveConnection() {
        Organization suspended = Organization.create("team", "Company", "owner", Instant.now());
        suspended.suspend(Instant.now());
        when(organizations.findById("org-1")).thenReturn(Optional.of(suspended));

        assertThatThrownBy(() -> service.start("conn-public", "/", false))
                .isInstanceOf(IllegalStateException.class);
        verify(oidc, never()).metadata(any());
    }

    @Test
    void consumeRejectsMissingOrMismatchedBrowserBinding() {
        when(redis.execute(any(DefaultRedisScript.class), anyList(), eq("wrong"))).thenReturn("__BINDING_MISMATCH__");

        assertThatThrownBy(() -> service.consume("state-1", "wrong"))
                .isInstanceOf(IllegalStateException.class);
    }
}
