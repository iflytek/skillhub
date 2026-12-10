package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.saml.SamlProtocolClient.Identity;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Purpose;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Ticket;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Transaction;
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
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
class SamlBrowserTransactionStoreIntegrationTest {
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    static LettuceConnectionFactory first, second;
    static SamlBrowserTransactionStore a, b;
    static StringRedisTemplate redis;
    static final Instant NOW = Instant.parse("2026-03-01T00:00:00Z");

    @BeforeAll
    static void open() {
        first = connection();
        second = connection();
        redis = new StringRedisTemplate(first);
        var mapper = new ObjectMapper().findAndRegisterModules();
        a = new SamlBrowserTransactionStore(redis, mapper);
        b = new SamlBrowserTransactionStore(new StringRedisTemplate(second), mapper);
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

    private static Transaction state() {
        return state("org", "connection", "revision");
    }

    private static Transaction state(String org, String connection, String revision) {
        return new Transaction(Purpose.LOGIN, org, connection, revision, "handle-1", null,
                "https://sp.example/portal/acs", "sp", "trust", "_" + UUID.randomUUID(), "/private/skill", null, null, null);
    }

    private static Identity identity() {
        return new Identity("https://idp.example", "employee", "_" + UUID.randomUUID(), "_" + UUID.randomUUID(), null);
    }

    @Test
    void twoNodesIssueOneConfirmationAndOneFinalDecision() throws Exception {
        var state = state();
        var ticket = a.ticket();
        a.start(ticket, state);
        var identity = identity();
        var delivery = race(node -> node.validated(ticket.handle(), ticket.binding(), state, identity, NOW));
        assertThat(delivery).filteredOn(t -> t != null).hasSize(1);
        Ticket confirmation = delivery.stream().filter(t -> t != null).findFirst().orElseThrow();
        assertThatThrownBy(() -> a.transaction(ticket.handle(), ticket.binding())).isInstanceOf(DomainBadRequestException.class);
        assertThat(b.confirmation(confirmation.handle(), confirmation.binding()).transaction()).isEqualTo(state);
        var confirmations = race(node -> {
            node.consume(confirmation.handle(), confirmation.binding());
            return true;
        });
        assertThat(confirmations).containsExactlyInAnyOrder(true, null);
    }

    private static <T> List<T> race(Function<SamlBrowserTransactionStore, T> action) throws Exception {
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

    private static <T> Callable<T> task(CyclicBarrier barrier, SamlBrowserTransactionStore node,
                                         Function<SamlBrowserTransactionStore, T> action) {
        return () -> {
            barrier.await(3, TimeUnit.SECONDS);
            try {
                return action.apply(node);
            } catch (DomainBadRequestException rejected) {
                return null;
            }
        };
    }

    @Test
    void twoTabsKeepSeparateProofsAndSignedIdsCannotBeReused() {
        var firstState = state();
        var secondState = state();
        var firstTicket = a.ticket();
        var secondTicket = b.ticket();
        a.start(firstTicket, firstState);
        b.start(secondTicket, secondState);
        var identity = identity();
        assertThatThrownBy(() -> b.transaction(firstTicket.handle(), secondTicket.binding())).isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> b.validated(firstTicket.handle(), secondTicket.binding(), firstState, identity, NOW))
                .isInstanceOf(DomainBadRequestException.class);
        assertThat(a.transaction(firstTicket.handle(), firstTicket.binding())).isEqualTo(firstState);
        var firstConfirmation = a.validated(firstTicket.handle(), firstTicket.binding(), firstState, identity, NOW);
        for (var replay : List.of(new Identity(identity.issuer(), identity.subject(), null, identity.assertionId(), null),
                new Identity(identity.issuer(), identity.subject(), identity.responseId(), "_" + UUID.randomUUID(), null))) {
            assertThatThrownBy(() -> b.validated(secondTicket.handle(), secondTicket.binding(), secondState, replay, NOW))
                    .isInstanceOf(DomainBadRequestException.class);
        }
        var secondConfirmation = b.validated(secondTicket.handle(), secondTicket.binding(), secondState, identity(), NOW);
        assertThatThrownBy(() -> a.consume(firstConfirmation.handle(), secondConfirmation.binding()))
                .isInstanceOf(DomainBadRequestException.class);
        b.consume(firstConfirmation.handle(), firstConfirmation.binding());
        assertThat(a.confirmation(secondConfirmation.handle(), secondConfirmation.binding()).transaction()).isEqualTo(secondState);
    }

    @Test
    void independentAuthoritiesCanUseTheSameSignedIdsWhileRevisionChangesRetainReplayProtection() {
        var identity = identity();
        var original = state("department-a", "staff", "revision-1");
        var ticket = a.ticket();
        a.start(ticket, original);
        a.validated(ticket.handle(), ticket.binding(), original, identity, NOW);
        for (var independent : List.of(state("department-b", "staff", "revision-1"),
                state("department-a", "contractors", "revision-1"))) {
            var next = b.ticket();
            b.start(next, independent);
            var accepted = b.validated(next.handle(), next.binding(), independent, identity, NOW);
            assertThat(a.confirmation(accepted.handle(), accepted.binding()).transaction()).isEqualTo(independent);
        }
        var revised = state("department-a", "staff", "revision-2");
        var next = b.ticket();
        b.start(next, revised);
        assertThatThrownBy(() -> b.validated(next.handle(), next.binding(), revised, identity, NOW))
                .isInstanceOf(DomainBadRequestException.class);
        var independentIssuer = new Identity("https://second-idp.example", identity.subject(),
                identity.responseId(), identity.assertionId(), null);
        var accepted = b.validated(next.handle(), next.binding(), revised, independentIssuer, NOW);
        assertThat(a.confirmation(accepted.handle(), accepted.binding()).transaction()).isEqualTo(revised);
    }

    @Test
    void confirmationInheritsRemainingLifetimeAndExpiredTransactionsFailClosed() {
        var state = state();
        var request = a.ticket();
        a.start(request, state);
        String key = "skillhub:{saml-browser}:request:" + request.handle();
        assertThat(redis.opsForValue().get(key)).doesNotContain(request.binding());
        redis.expire(key, Duration.ofSeconds(12));
        var confirmed = b.validated(request.handle(), request.binding(), state, identity(), NOW);
        String pending = "skillhub:{saml-browser}:confirm:" + confirmed.handle();
        assertThat(redis.getExpire(pending, TimeUnit.MILLISECONDS)).isBetween(1L, 12_000L);
        redis.expire(pending, Duration.ZERO);
        assertThatThrownBy(() -> a.consume(confirmed.handle(), confirmed.binding())).isInstanceOf(DomainBadRequestException.class);
        a.start(request, state);
        redis.expire(key, Duration.ZERO);
        assertThatThrownBy(() -> b.validated(request.handle(), request.binding(), state, identity(), NOW))
                .isInstanceOf(DomainBadRequestException.class);
    }
}
