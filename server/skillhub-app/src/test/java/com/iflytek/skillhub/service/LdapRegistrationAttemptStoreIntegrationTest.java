package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.service.LdapRegistrationAttemptStore.MembershipSelection;
import com.iflytek.skillhub.service.LdapRegistrationAttemptStore.PendingRegistration;
import java.time.Duration;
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
class LdapRegistrationAttemptStoreIntegrationTest {
    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    private static final String KEY_PREFIX = "skillhub:enterprise:ldap:registration:";
    private static final PendingRegistration PENDING = new PendingRegistration("org-1", "ldap-1", "admin-1", "rev-1",
            1, "employee", "51e52110-a2d9-4b2b-bb85-d9219f665791", new MembershipSelection("member-1", 2));

    private static LettuceConnectionFactory connections;
    private static StringRedisTemplate redis;
    private static LdapRegistrationAttemptStore store;

    @BeforeAll
    static void setUp() {
        connections = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connections.afterPropertiesSet();
        redis = new StringRedisTemplate(connections);
        store = new LdapRegistrationAttemptStore(new ObjectMapper(), redis);
    }

    @AfterAll
    static void tearDown() {
        if (connections != null) {
            connections.destroy();
        }
    }

    @Test
    void ticketIsBoundToItsActorOrganizationAndConnectionAndExpires() {
        String attempt = store.save(PENDING);
        assertThat(redis.getExpire(KEY_PREFIX + attempt, TimeUnit.SECONDS)).isBetween(1L, 300L);

        assertThatThrownBy(() -> store.read(attempt, "other-org", "ldap-1", "admin-1"))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> store.read(attempt, "org-1", "ldap-2", "admin-1"))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> store.read(attempt, "org-1", "ldap-1", "other-admin"))
                .isInstanceOf(DomainBadRequestException.class);
        assertThat(store.read(attempt, "org-1", "ldap-1", "admin-1")).isEqualTo(PENDING);

        redis.expire(KEY_PREFIX + attempt, Duration.ZERO);
        assertThatThrownBy(() -> store.read(attempt, "org-1", "ldap-1", "admin-1"))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void onlyOneConsumerCanUseTheTicketEvenAfterBothReadIt() throws Exception {
        String attempt = store.save(PENDING);
        var barrier = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> readThenConsume(attempt, barrier));
            var second = workers.submit(() -> readThenConsume(attempt, barrier));
            assertThat(first.get(5, TimeUnit.SECONDS)).isNotEqualTo(second.get(5, TimeUnit.SECONDS));
        }
        assertThatThrownBy(() -> store.read(attempt, "org-1", "ldap-1", "admin-1"))
                .isInstanceOf(DomainBadRequestException.class);
    }

    private static boolean readThenConsume(String attempt, CyclicBarrier barrier) throws Exception {
        var pending = store.read(attempt, "org-1", "ldap-1", "admin-1");
        barrier.await(5, TimeUnit.SECONDS);
        try {
            store.consume(attempt, pending);
            return true;
        } catch (DomainBadRequestException replay) {
            return false;
        }
    }
}
