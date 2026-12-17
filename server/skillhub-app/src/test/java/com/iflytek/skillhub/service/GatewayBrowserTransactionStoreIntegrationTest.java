package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.gateway.GatewayAccessProperties;
import com.iflytek.skillhub.auth.connection.gateway.GatewayConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationService;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.auth.connection.gateway.GatewayAssertionVerifier.Verified;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Purpose;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Ticket;
import com.iflytek.skillhub.service.GatewayBrowserTransactionStore.State;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.Optional;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
class GatewayBrowserTransactionStoreIntegrationTest {
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    static LettuceConnectionFactory first, second;
    static GatewayBrowserTransactionStore a, b;
    static StringRedisTemplate redis;
    static final Instant NOW = Instant.parse("2026-03-01T00:00:00Z");

    @BeforeAll
    static void open() {
        first = connection();
        second = connection();
        redis = new StringRedisTemplate(first);
        var mapper = new ObjectMapper().findAndRegisterModules();
        a = new GatewayBrowserTransactionStore(redis, mapper, new SamlBrowserTransactionStore(redis, mapper));
        var other = new StringRedisTemplate(second);
        b = new GatewayBrowserTransactionStore(other, mapper, new SamlBrowserTransactionStore(other, mapper));
    }

    @AfterAll
    static void close() {
        if (first != null) first.destroy();
        if (second != null) second.destroy();
    }

    private static LettuceConnectionFactory connection() {
        var connection = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connection.afterPropertiesSet();
        return connection;
    }

    private static State state() {
        return new State(Purpose.LOGIN, "org", "connection", "revision", "handle-1", null,
                "https://hub.example/callback", UUID.randomUUID().toString(), "/private/skill", "session", null, null);
    }

    @Test
    void signedLoginBindsBothBrowserStepsAndDiscardsGatewayRolesAndEmail() throws Exception {
        var keys = KeyPairGenerator.getInstance("RSA");
        keys.initialize(2048);
        var pair = keys.generateKeyPair();
        var config = new GatewayConnectionConfiguration("https://issuer.example", "acme", "https://gateway.example/login",
                List.of(new GatewayConnectionConfiguration.Key("one", Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                        NOW.plusSeconds(3600))));
        var target = new EnterpriseGatewayConnectionService.Snapshot("org", "connection", "revision", "handle-1",
                "Acme", config, null, "https://hub.example/callback");
        var access = new GatewayAccessProperties();
        access.setPublicBaseUrl("https://hub.example");
        var connections = mock(EnterpriseGatewayConnectionService.class);
        when(connections.requireActive("handle-1")).thenReturn(target);
        when(connections.current("org", "connection", null, null)).thenReturn(target);
        when(connections.coordinate(target, "member-42")).thenCallRealMethod();
        var orgs = mock(OrganizationRepository.class);
        var org = mock(Organization.class);
        when(org.getDisplayName()).thenReturn("Acme");
        when(orgs.findById("org")).thenReturn(Optional.of(org));
        var beans = new StaticListableBeanFactory();
        var associations = mock(EnterpriseIdentityAssociationService.class);
        beans.addBean("association", associations);
        var sessions = mock(GatewayLoginSessionService.class);
        Function<GatewayBrowserTransactionStore, EnterpriseGatewayFlowService> node = store -> new EnterpriseGatewayFlowService(
                connections, access, store, mock(SamlOriginalAccountProofService.class),
                beans.getBeanProvider(EnterpriseIdentityAssociationService.class), sessions, mock(LoginConnectionRepository.class),
                orgs, mock(OrganizationMembershipRepository.class), mock(ExternalIdentityRepository.class),
                mock(AuditLogService.class), mock(RequestIdAccessor.class), Clock.fixed(NOW, ZoneOffset.UTC));
        var firstNode = node.apply(a);
        var otherNode = node.apply(b);
        var original = new MockHttpServletRequest();
        var login = firstNode.startLogin("handle-1", "/private/skill", original);
        var query = UriComponentsBuilder.fromUri(login.authorizationUri()).build().getQueryParams();
        assertThat(query.getFirst("audience")).isEqualTo("acme");
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("one").build(),
                new JWTClaimsSet.Builder().issuer(config.issuer()).audience(config.audience()).subject("member-42")
                        .claim("nonce", query.getFirst("nonce")).jwtID(UUID.randomUUID().toString())
                        .issueTime(Date.from(NOW)).expirationTime(Date.from(NOW.plusSeconds(90)))
                        .claim("email", "admin@example.test").claim("role", "SUPER_ADMIN").build());
        jwt.sign(new RSASSASigner(pair.getPrivate()));
        String state = query.getFirst("state");
        String proof = login.ticket().binding();
        var ticket = otherNode.callback("handle-1", state, proof, jwt.serialize(), config.origin()).confirmation();
        assertThat(ticket).isNotNull();
        assertThatThrownBy(() -> firstNode.callback("handle-1", state, proof, jwt.serialize(), config.origin()))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> firstNode.accept(ticket.handle(), ticket.binding(), new MockHttpServletRequest()))
                .isInstanceOf(DomainBadRequestException.class);
        var preview = firstNode.preview(ticket.handle(), ticket.binding(), original);
        assertThat(preview.subjectSummary()).doesNotContain("member-42");
        verifyNoInteractions(sessions);
        assertThat(otherNode.accept(ticket.handle(), ticket.binding(), original)).isEqualTo("/private/skill");
        var identity = ArgumentCaptor.forClass(IdentityAssertion.class);
        verify(sessions).login(eq(associations), eq(target), identity.capture(), any(), eq(original));
        assertThat(identity.getValue().subject().value()).isEqualTo("member-42");
        assertThat(identity.getValue().email()).isEmpty();
        assertThat(identity.getValue().attributes()).isEmpty();
        assertThatThrownBy(() -> firstNode.accept(ticket.handle(), ticket.binding(), original))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void onlyOneNodeCanRedeemTheChallengeAndOnlyOneConfirmationCanCommit() throws Exception {
        var state = state();
        var start = a.start(state);
        var other = b.start(state());
        assertThatThrownBy(() -> b.request(start.handle(), other.binding())).isInstanceOf(DomainBadRequestException.class);
        assertThat(b.request(start.handle(), start.binding())).isEqualTo(state);
        var identity = new Verified("member", UUID.randomUUID().toString(), NOW.plusSeconds(60), NOW.plusSeconds(300));
        var delivery = race(node -> node.validated(start.handle(), start.binding(), state, "issuer", identity, NOW));
        assertThat(delivery).filteredOn(t -> t != null).hasSize(1);
        Ticket confirmation = delivery.stream().filter(t -> t != null).findFirst().orElseThrow();
        assertThatThrownBy(() -> a.request(start.handle(), start.binding())).isInstanceOf(DomainBadRequestException.class);
        var secondState = b.request(other.handle(), other.binding());
        assertThatThrownBy(() -> b.validated(other.handle(), other.binding(), secondState, "issuer", identity, NOW))
                .isInstanceOf(DomainBadRequestException.class);
        assertThat(b.confirmation(confirmation.handle(), confirmation.binding()).state()).isEqualTo(state);
        var confirmations = race(node -> {
            node.consume(confirmation.handle(), confirmation.binding());
            return true;
        });
        assertThat(confirmations).containsExactlyInAnyOrder(true, null);
    }

    @Test
    void missingStateCannotBeRecreatedFromTheSignedPayload() {
        var state = state();
        var start = a.start(state);
        redis.expire("skillhub:{gateway-browser}:request:" + start.handle(), Duration.ZERO);
        var identity = new Verified("member", UUID.randomUUID().toString(), NOW.plusSeconds(60), NOW.plusSeconds(300));
        assertThatThrownBy(() -> b.validated(start.handle(), start.binding(), state, "issuer", identity, NOW))
                .isInstanceOf(DomainBadRequestException.class);
    }

    private static <T> List<T> race(Function<GatewayBrowserTransactionStore, T> action) throws Exception {
        var barrier = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var tasks = List.of(task(barrier, a, action), task(barrier, b, action));
            var results = pool.invokeAll(tasks, 5, TimeUnit.SECONDS);
            return java.util.Arrays.asList(results.get(0).get(), results.get(1).get());
        } finally {
            pool.shutdownNow();
        }
    }

    private static <T> Callable<T> task(CyclicBarrier barrier, GatewayBrowserTransactionStore node,
                                         Function<GatewayBrowserTransactionStore, T> action) {
        return () -> {
            barrier.await(3, TimeUnit.SECONDS);
            try {
                return action.apply(node);
            } catch (DomainBadRequestException rejected) {
                return null;
            }
        };
    }
}
