package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.federation.core.Assurance;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.PendingLogin;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.Ticket;
import com.iflytek.skillhub.service.OrganizationOidcSelfLinkService.ActorProof;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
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
