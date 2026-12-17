package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.auth.connection.workplace.Workplace;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.cas.CasAccessProperties;
import com.iflytek.skillhub.auth.connection.cas.CasConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.cas.CasProtocolClient;
import com.iflytek.skillhub.auth.connection.cas.CasProtocolException;
import com.iflytek.skillhub.auth.connection.oidc.OidcConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.oidc.OidcLoginProtocolClient;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.repository.SamlOriginalAccountQueryRepository.Source;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociation;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationService;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentity;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.core.Assurance;
import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.federation.core.IdentityCorrelationStage;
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
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.service.EnterpriseCasConnectionService.ActiveConnection;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.PendingLogin;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.Ticket;
import com.iflytek.skillhub.service.OrganizationOidcSelfLinkService.ActorProof;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.util.UriUtils;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
class EnterpriseLoginConfirmationStoreIntegrationTest {
    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    private static final String KEY_PREFIX = "skillhub:enterprise:oidc:confirmation:";
    private static final PendingLogin PENDING = new PendingLogin("handle-1", "revision-1", "/dashboard",
            new IdentityAssertion(Optional.of("org-1"), "connection-1", URI.create("https://idp.example.test"),
                    new SubjectRef(SubjectType.OIDC, "subject-1"), Optional.empty(), Optional.of("alice"),
                    Optional.of("Alice"), Optional.empty(), Set.of(new Assurance("oidc.id_token")),
                    Instant.parse("2026-09-01T00:00:00Z"), Map.of()), "alice", null);

    private static LettuceConnectionFactory connections;
    private static StringRedisTemplate redis;
    private static EnterpriseLoginConfirmationStore store;

    @BeforeAll
    static void setUp() {
        connections = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connections.afterPropertiesSet();
        redis = new StringRedisTemplate(connections);
        store = new EnterpriseLoginConfirmationStore(new ObjectMapper().findAndRegisterModules(), redis);
    }

    @AfterAll
    static void tearDown() {
        if (connections != null) {
            connections.destroy();
        }
    }

    @Test
    void ldapConfirmationIsSingleUseAndOnlyTheOriginalBrowserCanConsumeIt() {
        var pending = new EnterpriseLoginConfirmationStore.PendingLdap("staff", "revision", 2L, "registration",
                3L, "/dashboard", PENDING.assertion(), "employee@example.test");
        String attempt = store.saveLdap(pending, "browser-one");
        assertThat(EnterpriseLoginConfirmationStore.isLdapToken(attempt)).isTrue();
        assertThatThrownBy(() -> store.ldap(attempt, "browser-two", true)).isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> store.read(attempt, "browser-one")).isInstanceOf(DomainBadRequestException.class);
        assertThat(store.ldap(attempt, "browser-one", false)).isEqualTo(pending);
        assertThat(store.ldap(attempt, "browser-one", true)).isEqualTo(pending);
        assertThatThrownBy(() -> store.ldap(attempt, "browser-one", true)).isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void originalOidcReauthenticationRequiresTheSameBrowserActorAndCanOnlyResumeOneSamlFlow() {
        var now = Instant.parse("2026-12-09T10:00:00Z");
        var organization = Organization.create("org", "Organization", "owner", now);
        var source = LoginConnection.createOrganization(organization.getId(), "OIDC", "owner", now);
        source.recordSuccessfulTest("revision", now);
        source.activate("revision", now);
        var organizations = mock(OrganizationRepository.class);
        var connectionsRepo = mock(LoginConnectionRepository.class);
        var revisions = mock(LoginConnectionRevisionRepository.class);
        var revision = mock(LoginConnectionRevision.class);
        var client = mock(OidcLoginProtocolClient.class);
        var config = new OidcConnectionConfiguration("https://idp.example.test", "client");
        var rollout = new EnterpriseIdentityRolloutProperties();
        rollout.setOidcLoginEnabled(true);
        rollout.setOrganizationAllowlist(Set.of(organization.getId()));
        rollout.setOidcCallbackBaseUri("https://hub.example.test");
        String handle = source.getPublicHandle();
        when(organizations.findById(organization.getId())).thenReturn(Optional.of(organization));
        when(connectionsRepo.findByPublicHandle(handle)).thenReturn(Optional.of(source));
        when(revisions.findById("revision")).thenReturn(Optional.of(revision));
        when(revision.getId()).thenReturn("revision");
        when(revision.getSecretBindingVersion()).thenReturn(1L);
        when(revision.getConfiguration()).thenReturn(config);
        when(client.metadata(config)).thenReturn(new OidcLoginProtocolClient.ProviderMetadata(
                URI.create("https://idp.example.test/authorize"), null, null, null));
        var mapper = new ObjectMapper().findAndRegisterModules();
        var first = new EnterpriseLoginStartService(connectionsRepo, revisions, organizations, rollout, client, mapper, redis);
        var second = new EnterpriseLoginStartService(connectionsRepo, revisions, organizations, rollout, client, mapper, redis);
        var actor = new OrganizationOidcSelfLinkService.BrowserActor("employee", "original-session");
        var binding = new SamlOriginalAccountProofService.Binding(organization.getId(), "target", "target-revision", null, 0,
                new ActorProof(actor.userId(), "member", 0, actor.sessionHash(), now));
        var challenge = new SamlOriginalAccountProofService.OidcChallenge(binding,
                new Source(source.getId(), "revision", 2, "identity"));
        var start = first.startOriginalProof(handle, challenge);
        var otherTab = second.startOriginalProof(handle, challenge);
        String state = start.transaction().state();
        String cookie = start.browserBinding();
        String key = "skillhub:enterprise:oidc:saml-link:tx:" + state;
        assertThat(start.authorizationUri().getQuery()).contains("prompt=login", "max_age=0", "nonce=", "code_challenge_method=S256");
        assertThat(otherTab.transaction().nonce()).isNotEqualTo(start.transaction().nonce());
        assertThat(redis.opsForValue().get(key)).doesNotContain(cookie);
        assertThat(redis.getExpire(key, TimeUnit.SECONDS)).isBetween(1L, 300L);
        assertThatThrownBy(() -> second.consume(state, cookie)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> second.consumeOriginalProof(state, otherTab.browserBinding(), handle, actor))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> second.consumeOriginalProof(state, cookie, "other-handle", actor))
                .isInstanceOf(IllegalStateException.class);
        for (var other : List.of(new OrganizationOidcSelfLinkService.BrowserActor("employee", "different-session"),
                new OrganizationOidcSelfLinkService.BrowserActor("another-employee", actor.sessionHash()))) {
            assertThatThrownBy(() -> second.consumeOriginalProof(state, cookie, handle, other))
                    .isInstanceOf(IllegalStateException.class);
        }
        assertThat(second.consumeOriginalProof(state, cookie, handle, actor).originalProof()).isEqualTo(challenge);
        assertThatThrownBy(() -> first.consumeOriginalProof(state, cookie, handle, actor)).isInstanceOf(IllegalStateException.class);
        redis.expire("skillhub:enterprise:oidc:saml-link:tx:" + otherTab.transaction().state(), Duration.ZERO);
        assertThatThrownBy(() -> first.consumeOriginalProof(otherTab.transaction().state(), otherTab.browserBinding(), handle, actor))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void browserBindingAndExpiryProtectReadAndOneTimeConsumption() {
        Ticket ticket = store.save(PENDING);
        Ticket other = store.save(PENDING);
        String key = KEY_PREFIX + ticket.attempt();

        assertThat(ticket.attempt()).matches("a[A-Za-z0-9_-]{43}");
        assertThat(redis.opsForValue().get(key)).doesNotContain(ticket.binding());
        assertThat(redis.getExpire(key, TimeUnit.SECONDS)).isBetween(1L, 300L);
        assertThatThrownBy(() -> store.read(ticket.attempt(), null)).isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> store.consume(ticket.attempt(), other.binding()))
                .isInstanceOf(DomainBadRequestException.class);
        assertThat(store.read(ticket.attempt(), ticket.binding())).isEqualTo(PENDING);
        assertThat(store.read(ticket.attempt(), ticket.binding())).isEqualTo(PENDING);
        assertThat(store.consume(ticket.attempt(), ticket.binding())).isEqualTo(PENDING);
        assertThatThrownBy(() -> store.consume(ticket.attempt(), ticket.binding()))
                .isInstanceOf(DomainBadRequestException.class);

        redis.expire(KEY_PREFIX + other.attempt(), Duration.ZERO);
        assertThatThrownBy(() -> store.read(other.attempt(), other.binding())).isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void workplaceCallbacksBindHandlePurposeAndBrowserAcrossNodesAndExpire() {
        var other = new EnterpriseLoginConfirmationStore(new ObjectMapper().findAndRegisterModules(), redis);
        var tx = new WorkplaceLoginService.Transaction(Workplace.DINGTALK, "org", "connection", "handle",
                "revision", null, "/resource", null, null);
        var ticket = store.saveWorkplace(tx);
        var second = other.saveWorkplace(tx);
        assertThatThrownBy(() -> other.consumeWorkplace(ticket.attempt(), ticket.binding(), "other"))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> other.consumeWorkplace(ticket.attempt(), second.binding(), "handle"))
                .isInstanceOf(DomainBadRequestException.class);
        String forgedTrial = "dt" + ticket.attempt().substring(2);
        assertThatThrownBy(() -> other.consumeWorkplace(forgedTrial, ticket.binding(), "handle"))
                .isInstanceOf(DomainBadRequestException.class);
        assertThat(other.consumeWorkplace(ticket.attempt(), ticket.binding(), "handle")).isEqualTo(tx);
        assertThatThrownBy(() -> store.consumeWorkplace(ticket.attempt(), ticket.binding(), "handle"))
                .isInstanceOf(DomainBadRequestException.class);
        var key = redis.keys("skillhub:enterprise:workplace:tx:*").iterator().next();
        assertThat(redis.getExpire(key, TimeUnit.SECONDS)).isBetween(1L, 300L);
        redis.expire(key, Duration.ZERO);
        assertThatThrownBy(() -> store.consumeWorkplace(second.attempt(), second.binding(), "handle"))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void selfLinkNeedsItsOwnAttemptPrefixAndRedisNamespace() {
        var proof = new ActorProof("user-1", "membership-1", 4, "session-proof",
                Instant.parse("2026-09-01T00:00:00Z"));
        var pending = new PendingLogin(PENDING.publicHandle(), PENDING.revisionId(), PENDING.returnTo(),
                PENDING.assertion(), PENDING.accountName(), proof);
        var ticket = store.save(pending);

        assertThat(ticket.attempt()).matches("b[A-Za-z0-9_-]{43}");
        var key = "skillhub:enterprise:oidc:self-link:confirmation:" + ticket.attempt();
        assertThat(redis.hasKey(key)).isTrue();
        assertThat(redis.hasKey(KEY_PREFIX + ticket.attempt())).isFalse();
        String ordinaryAttempt = "a" + ticket.attempt().substring(1);
        assertThatThrownBy(() -> store.read(ordinaryAttempt, ticket.binding())).isInstanceOf(DomainBadRequestException.class);

        // Even an inconsistent migrated record cannot change a binding into an ordinary sign-in.
        redis.opsForValue().set(KEY_PREFIX + ordinaryAttempt, redis.opsForValue().get(key), Duration.ofMinutes(1));
        assertThatThrownBy(() -> store.read(ordinaryAttempt, ticket.binding())).isInstanceOf(DomainBadRequestException.class);
        assertThat(store.read(ticket.attempt(), ticket.binding())).isEqualTo(pending);
        assertThat(store.consume(ticket.attempt(), ticket.binding())).isEqualTo(pending);
    }

    @Test
    void onlyOneConcurrentActionCanConsumeTheSamePendingIdentity() throws Exception {
        Ticket ticket = store.save(PENDING);
        var startTogether = new CyclicBarrier(2);
        try (var actions = Executors.newFixedThreadPool(2)) {
            var first = actions.submit(() -> consumeAfterBarrier(ticket, startTogether));
            var second = actions.submit(() -> consumeAfterBarrier(ticket, startTogether));
            assertThat(first.get(5, TimeUnit.SECONDS)).isNotEqualTo(second.get(5, TimeUnit.SECONDS));
        }
    }

    @AfterEach
    void clearRequestAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void casCallbackScopeAndBrowserProofAreCheckedBeforeConcurrentConsumptionAcrossInstances() throws Exception {
        var fixture = new CasFlowFixture();
        var firstNode = fixture.service(store);
        var secondNode = fixture.service(new EnterpriseLoginConfirmationStore(new ObjectMapper().findAndRegisterModules(), redis));
        var first = firstNode.start("cas-handle", "/dashboard?tab=skills");
        var other = secondNode.start("cas-handle", "/%2e%2e/escape");
        var browser = browser("prior-user");

        assertThatThrownBy(() -> secondNode.callback("other-handle", first.browserProof().attempt(), "ST-first",
                first.browserProof().binding(), browser)).isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> finishCallback(secondNode, first, "ST-first", other.browserProof().binding(), browser))
                .isInstanceOf(DomainBadRequestException.class);
        String wrongPurpose = "l" + first.browserProof().attempt().substring(1);
        assertThatThrownBy(() -> secondNode.callback("cas-handle", wrongPurpose, "ST-first",
                first.browserProof().binding(), browser)).isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> finishCallback(firstNode, first, "PT-invalid", first.browserProof().binding(), browser))
                .isInstanceOf(DomainBadRequestException.class);
        verify(fixture.protocol, times(0)).validate(any(), anyString(), anyString());

        var together = new CyclicBarrier(2);
        Ticket confirmation;
        try (var workers = Executors.newFixedThreadPool(2)) {
            var one = workers.submit(() -> raceCallback(firstNode, first, together));
            var two = workers.submit(() -> raceCallback(secondNode, first, together));
            var resultOne = one.get(5, TimeUnit.SECONDS);
            var resultTwo = two.get(5, TimeUnit.SECONDS);
            assertThat(List.of(Optional.ofNullable(resultOne), Optional.ofNullable(resultTwo)))
                    .filteredOn(Optional::isPresent).hasSize(1);
            confirmation = resultOne != null ? resultOne : resultTwo;
        }
        String service = URLDecoder.decode(first.authorizationUri().getRawQuery().substring("service=".length()),
                StandardCharsets.UTF_8);
        assertThat(service).isEqualTo(first.callbackUri() + "?state=" + first.browserProof().attempt());
        verify(fixture.protocol).validate(CasFlowFixture.CONFIG, service, "ST-first");
        verifyNoInteractions(fixture.associations);
        assertThat(browser.getSession().getAttribute("platformPrincipal"))
                .isInstanceOfSatisfying(PlatformPrincipal.class, user -> assertThat(user.userId()).isEqualTo("prior-user"));
        assertThat(firstNode.cancel(confirmation.attempt(), confirmation.binding(), browser))
                .isEqualTo("/login?returnTo=%2Fdashboard%3Ftab%3Dskills");
        assertThatThrownBy(() -> firstNode.confirm(confirmation.attempt(), confirmation.binding(), browser))
                .isInstanceOf(DomainBadRequestException.class);

        var otherConfirmation = finishCallback(secondNode, other, "ST-other", other.browserProof().binding(), browser);
        assertThat(secondNode.cancel(otherConfirmation.attempt(), otherConfirmation.binding(), browser))
                .isEqualTo("/login?returnTo=%2F");

        var looping = secondNode.start("cas-handle", "/portal/login/organization-confirmation");
        var loopingConfirmation = finishCallback(secondNode, looping, "ST-looping", looping.browserProof().binding(), browser);
        assertThat(secondNode.cancel(loopingConfirmation.attempt(), loopingConfirmation.binding(), browser))
                .isEqualTo("/login?returnTo=%2F");
    }

    @Test
    void casCallbackAndConfirmationRejectChangedAuthorityAndNeverResubmitATicket() {
        var fixture = new CasFlowFixture();
        var cas = fixture.service(store);
        var browser = browser("prior-user");
        var failed = cas.start("cas-handle", "/");
        when(fixture.protocol.validate(eq(CasFlowFixture.CONFIG), anyString(), eq("ST-failed")))
                .thenThrow(new CasProtocolException(CasProtocolException.Reason.INVALID_TICKET));
        for (int request = 0; request < 2; request++) {
            assertThatThrownBy(() -> finishCallback(cas, failed, "ST-failed", failed.browserProof().binding(), browser))
                    .isInstanceOf(DomainBadRequestException.class);
        }
        verify(fixture.protocol).validate(eq(CasFlowFixture.CONFIG), anyString(), eq("ST-failed"));

        var preConfirmation = cas.start("cas-handle", "/");
        var preCallback = cas.start("cas-handle", "/");
        when(fixture.connections.requireActive("cas-handle")).thenReturn(new ActiveConnection("org", "connection",
                "new-revision", "cas-handle", "Company CAS", CasFlowFixture.CONFIG, null));
        assertThatThrownBy(() -> finishCallback(cas, preCallback, "ST-stale", preCallback.browserProof().binding(), browser))
                .isInstanceOf(DomainBadRequestException.class);
        when(fixture.connections.requireActive("cas-handle")).thenReturn(new ActiveConnection("org", "connection",
                "revision", "cas-handle", "Company CAS", CasFlowFixture.CONFIG, null));
        fixture.access.setPublicBaseUrl("https://skillhub.example.test/moved");
        assertThatThrownBy(() -> finishCallback(cas, preCallback, "ST-stale", preCallback.browserProof().binding(), browser))
                .isInstanceOf(DomainBadRequestException.class);
        fixture.access.setPublicBaseUrl("https://skillhub.example.test/portal");
        var confirmation = finishCallback(cas, preConfirmation, "ST-pending", preConfirmation.browserProof().binding(), browser);
        when(fixture.connections.requireActive("cas-handle")).thenReturn(new ActiveConnection("org", "connection",
                "revision", "cas-handle", "Company CAS", CasFlowFixture.CONFIG, CasFlowFixture.NOW));

        assertThatThrownBy(() -> finishCallback(cas, preCallback, "ST-stale", preCallback.browserProof().binding(), browser))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> cas.confirm(confirmation.attempt(), confirmation.binding(), browser))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> cas.cancel(confirmation.attempt(), confirmation.binding(), browser))
                .isInstanceOf(DomainBadRequestException.class);
        when(fixture.connections.requireActive("cas-handle")).thenReturn(new ActiveConnection("org", "connection",
                "revision", "cas-handle", "Company CAS", CasFlowFixture.CONFIG, null));
        assertThatThrownBy(() -> cas.confirmation(confirmation.attempt(), confirmation.binding(), browser))
                .isInstanceOf(DomainBadRequestException.class);
        verify(fixture.protocol, times(0)).validate(eq(CasFlowFixture.CONFIG), anyString(), eq("ST-stale"));
        verifyNoInteractions(fixture.associations, fixture.sessionOrigins);
    }

    @Test
    void casLoginCancelKeepsRedisFailureRetryable() {
        var fixture = new CasFlowFixture();
        var failingRedis = mock(StringRedisTemplate.class);
        when(failingRedis.execute(any(org.springframework.data.redis.core.script.RedisScript.class), any(), anyString()))
                .thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("fixture unavailable"));
        var failingStore = new EnterpriseLoginConfirmationStore(new ObjectMapper(), failingRedis);
        var cas = fixture.service(failingStore);

        assertThatThrownBy(() -> cas.cancel("c" + "a".repeat(43), "b".repeat(43), browser("prior-user")))
                .isInstanceOf(org.springframework.data.redis.RedisConnectionFailureException.class);
    }

    @Test
    void casConfirmedLoginCreatesAnOriginOnlyAfterExplicitDecisionAndForTheAssociatedAccount() {
        Instant connectionRevokedAt = CasFlowFixture.NOW.minusSeconds(60);
        var fixture = new CasFlowFixture(connectionRevokedAt);
        var cas = fixture.service(store);
        var browser = browser("prior-user");
        String oldSession = browser.getSession().getId();
        var started = cas.start("cas-handle", "/dashboard");
        var ticket = finishCallback(cas, started, "ST-login", started.browserProof().binding(), browser);

        assertThat(cas.confirmation(ticket.attempt(), ticket.binding(), browser).accountName()).isEqualTo("cas-user");
        assertThat(browser.getSession().getId()).isEqualTo(oldSession);
        verifyNoInteractions(fixture.associations, fixture.sessionOrigins);

        var result = new EnterpriseIdentityAssociation("identity", "employee", "member",
                IdentityCorrelationStage.PRE_PROVISIONED_SUBJECT, true);
        when(fixture.associations.associateCasWithAuthorityCheck(any(), eq("asserted@example.test"), any())).thenAnswer(call -> {
            IdentityAssertion assertion = call.getArgument(0);
            assertThat(assertion.subject()).isEqualTo(new SubjectRef(SubjectType.CAS, "exact-subject"));
            assertThat(assertion.email()).isEmpty();
            call.<Runnable>getArgument(2).run();
            return result;
        });
        var account = mock(UserAccount.class);
        when(account.getId()).thenReturn("employee");
        when(account.getDisplayName()).thenReturn("Platform Employee");
        when(account.isActive()).thenReturn(true);
        when(fixture.accounts.findLockedFreshById("employee")).thenReturn(Optional.of(account));
        when(fixture.memberships.findByOrganizationIdAndId("org", "member")).thenReturn(Optional.of(fixture.member));
        when(fixture.memberships.lockActiveAuthorityForRead("org", "member", "employee", 3)).thenReturn(true);
        var identity = mock(ExternalIdentity.class);
        when(identity.isActive()).thenReturn(true);
        when(identity.getConnectionId()).thenReturn("connection");
        when(identity.getUserId()).thenReturn("employee");
        when(fixture.identities.findByOrganizationIdAndId("org", "identity")).thenReturn(Optional.of(identity));

        assertThat(cas.confirm(ticket.attempt(), ticket.binding(), browser)).isEqualTo("/dashboard");
        assertThat(browser.getSession().getId()).isNotEqualTo(oldSession);
        assertThat(browser.getSession().getAttribute("platformPrincipal"))
                .isInstanceOfSatisfying(PlatformPrincipal.class, user -> {
                    assertThat(user.userId()).isEqualTo("employee");
                    assertThat(user.oauthProvider()).isEqualTo("enterprise-cas:connection");
                });
        verify(fixture.sessionOrigins).recordCas(browser.getSession().getId(), "employee", fixture.organization,
                fixture.member, "connection", "revision", result, connectionRevokedAt);
        assertThatThrownBy(() -> cas.confirm(ticket.attempt(), ticket.binding(), browser))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void casSelfLinkRequiresLocalProofAndTheSameSessionThroughConfirmation() {
        var fixture = new CasFlowFixture();
        var cas = fixture.service(store);
        var original = browser("employee");
        var otherSession = browser("employee");
        var tokenRequest = browser("employee");
        tokenRequest.addHeader("Authorization", "Bearer token-fixture");
        assertThatThrownBy(() -> cas.prepareLink("org", "connection", "password", tokenRequest))
                .isInstanceOf(DomainForbiddenException.class);
        doThrow(new AuthFlowException(HttpStatus.UNAUTHORIZED, "error.auth.required"))
                .when(fixture.localAuth).reauthenticate("employee", "wrong-password");
        assertThatThrownBy(() -> cas.prepareLink("org", "connection", "wrong-password", original))
                .isInstanceOf(DomainBadRequestException.class);
        verifyNoInteractions(fixture.protocol);

        var started = cas.prepareLink("org", "connection", "password", original);
        assertThatThrownBy(() -> finishCallback(cas, started, "ST-link", started.browserProof().binding(), otherSession))
                .isInstanceOf(DomainBadRequestException.class);
        var ticket = finishCallback(cas, started, "ST-link", started.browserProof().binding(), original);
        assertThat(ticket.attempt()).startsWith("l");
        assertThatThrownBy(() -> cas.confirm(ticket.attempt(), ticket.binding(), otherSession))
                .isInstanceOf(DomainBadRequestException.class);
        assertThat(cas.confirmation(ticket.attempt(), ticket.binding(), original).platformAccountName())
                .isEqualTo("Platform employee");
        verifyNoInteractions(fixture.associations);
        doAnswer(call -> {
            call.<Runnable>getArgument(5).run();
            return null;
        }).when(fixture.associations).linkVerifiedActor(any(), eq("employee"), eq("member"), eq(3L), any(), any());

        var session = original.getSession();
        assertThat(cas.confirm(ticket.attempt(), ticket.binding(), original)).isEqualTo("/dashboard/organizations?casLink=linked");
        assertThat(original.getSession()).isSameAs(session);
        verify(fixture.associations).linkVerifiedActor(any(), eq("employee"), eq("member"), eq(3L), any(), any());
        verifyNoInteractions(fixture.sessionOrigins);
    }

    @Test
    void casTransactionStorageOutageFailsBeforePostingATicket() {
        var fixture = new CasFlowFixture();
        var started = fixture.service(store).start("cas-handle", "/dashboard");
        var unavailable = mock(StringRedisTemplate.class);
        when(unavailable.opsForValue()).thenThrow(new RedisConnectionFailureException("fixture Redis outage"));
        var cas = fixture.service(new EnterpriseLoginConfirmationStore(new ObjectMapper().findAndRegisterModules(), unavailable));

        assertThatThrownBy(() -> finishCallback(cas, started, "ST-redis", started.browserProof().binding(), browser("employee")))
                .isInstanceOf(DomainBadRequestException.class);
        verify(fixture.protocol, times(0)).validate(any(), anyString(), anyString());
    }

    private static Ticket raceCallback(EnterpriseCasAuthService node, EnterpriseCasAuthService.StartResult started,
                                       CyclicBarrier barrier) throws Exception {
        barrier.await(5, TimeUnit.SECONDS);
        try {
            return finishCallback(node, started, "ST-first", started.browserProof().binding(), browser("prior-user"));
        } catch (DomainBadRequestException consumed) {
            return null;
        }
    }

    private static Ticket finishCallback(EnterpriseCasAuthService node, EnterpriseCasAuthService.StartResult started,
                                         String ticket, String binding, MockHttpServletRequest browser) {
        return node.callback("cas-handle", started.browserProof().attempt(), ticket, binding, browser).confirmation();
    }

    private static MockHttpServletRequest browser(String username) {
        var browser = new MockHttpServletRequest();
        var principal = new PlatformPrincipal(username, "Platform " + username, null, null, "local", Set.of("USER"));
        browser.setUserPrincipal(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        browser.getSession().setAttribute("platformPrincipal", principal);
        return browser;
    }

    private static class CasFlowFixture {
        private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");
        private static final CasConnectionConfiguration CONFIG = new CasConnectionConfiguration("company",
                "https://cas.example.test", CasConnectionConfiguration.Version.CAS_3_0, null);
        private final CasAccessProperties access = new CasAccessProperties();
        private final EnterpriseCasConnectionService connections = mock(EnterpriseCasConnectionService.class);
        private final CasProtocolClient protocol = mock(CasProtocolClient.class);
        private final EnterpriseIdentityAssociationService associations = mock(EnterpriseIdentityAssociationService.class);
        private final OrganizationRepository organizations = mock(OrganizationRepository.class);
        private final OrganizationMembershipRepository memberships = mock(OrganizationMembershipRepository.class);
        private final Organization organization = mock(Organization.class);
        private final OrganizationMembership member = mock(OrganizationMembership.class);
        private final LocalAuthService localAuth = mock(LocalAuthService.class);
        private final IdentitySessionOriginService sessionOrigins = mock(IdentitySessionOriginService.class);
        private final UserAccountRepository accounts = mock(UserAccountRepository.class);
        private final ExternalIdentityRepository identities = mock(ExternalIdentityRepository.class);

        private CasFlowFixture() {
            this(null);
        }

        private CasFlowFixture(Instant connectionRevokedAt) {
            access.setEnabled(true);
            access.setSelfLinkEnabled(true);
            access.setAllowedOrganizations(Set.of("acme"));
            access.setPublicBaseUrl("https://skillhub.example.test/portal/");
            var snapshot = new ActiveConnection("org", "connection", "revision", "cas-handle", "Company CAS", CONFIG,
                    connectionRevokedAt);
            when(connections.requireActive("cas-handle")).thenReturn(snapshot);
            when(connections.requireActive("org", "connection")).thenReturn(snapshot);
            when(connections.coordinate(eq(snapshot), eq("exact-subject"))).thenReturn(new ExternalIdentityCoordinate(
                    Optional.of("org"), "connection", URI.create("urn:skillhub:cas:company"),
                    new SubjectRef(SubjectType.CAS, "exact-subject")));
            when(protocol.loginUri(eq(CONFIG), anyString())).thenAnswer(call -> URI.create(
                    "https://cas.example.test/login?service=" + UriUtils.encode(call.<String>getArgument(1), StandardCharsets.UTF_8)));
            when(protocol.validate(eq(CONFIG), anyString(), anyString())).thenReturn(
                    new CasProtocolClient.CasIdentity("exact-subject", "cas-user", "asserted@example.test"));
            when(organization.getSlug()).thenReturn("acme");
            when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
            when(organization.getDisplayName()).thenReturn("Acme");
            when(organization.getAuthorityVersion()).thenReturn(2L);
            when(organizations.findById("org")).thenReturn(Optional.of(organization));
            when(member.getId()).thenReturn("member");
            when(member.getAuthorityVersion()).thenReturn(3L);
            when(member.getStatus()).thenReturn(OrganizationMembershipStatus.ACTIVE);
            when(memberships.findCurrentByOrganizationIdAndUserId("org", "employee")).thenReturn(Optional.of(member));
            when(localAuth.canReauthenticate("employee")).thenReturn(true);
            var platformAccount = mock(UserAccount.class);
            when(platformAccount.getDisplayName()).thenReturn("Platform employee");
            when(accounts.findById("employee")).thenReturn(Optional.of(platformAccount));
        }

        private EnterpriseCasAuthService service(EnterpriseLoginConfirmationStore proofs) {
            var beans = new StaticListableBeanFactory(Map.of("associationService", associations));
            var transactionManager = mock(PlatformTransactionManager.class);
            when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
            return new EnterpriseCasAuthService(connections, mock(LoginConnectionRepository.class), access, protocol, proofs,
                    beans.getBeanProvider(EnterpriseIdentityAssociationService.class), identities, organizations, memberships,
                    accounts, mock(UserRoleBindingRepository.class), new PlatformSessionService(), sessionOrigins, localAuth,
                    transactionManager, Clock.fixed(NOW, ZoneOffset.UTC));
        }
    }

    private boolean consumeAfterBarrier(Ticket ticket, CyclicBarrier startTogether) throws Exception {
        startTogether.await(5, TimeUnit.SECONDS);
        try {
            assertThat(store.consume(ticket.attempt(), ticket.binding())).isEqualTo(PENDING);
            return true;
        } catch (DomainBadRequestException consumed) {
            return false;
        }
    }
}
