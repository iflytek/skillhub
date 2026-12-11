package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Real Redis verifies the browser transaction's atomic claim and node independence. */
@Testcontainers
class FeishuLoginTransactionRedisIntegrationTest {
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate redis;

    private final LoginConnectionRepository connections = mock(LoginConnectionRepository.class);
    private final LoginConnectionRevisionRepository revisions = mock(LoginConnectionRevisionRepository.class);
    private final OrganizationRepository organizations = mock(OrganizationRepository.class);
    private final FeishuProtocolClient protocol = mock(FeishuProtocolClient.class);
    private final EnterpriseIdentityRolloutProperties rollout = new EnterpriseIdentityRolloutProperties();
    private LoginConnection connection;
    private LoginConnectionRevision revision;
    private FeishuLoginStartService nodeA;
    private FeishuLoginStartService nodeB;

    @BeforeAll
    static void startRedis() {
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(connectionFactory);
        redis.afterPropertiesSet();
    }

    @AfterAll
    static void stopRedis() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @BeforeEach
    void setUp() {
        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
        rollout.setOidcLoginEnabled(true);
        rollout.setOrganizationAllowlist(Set.of("org-1"));
        rollout.setOidcCallbackBaseUri("https://hub.example");
        var now = Instant.parse("2026-12-10T00:00:00Z");
        connection = LoginConnection.createOrganizationFeishu("org-1", "Feishu", "admin", now);
        var configuration = new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of(), null, null, null);
        revision = LoginConnectionRevision.createFeishu(connection.getId(), 1, configuration, 1L, "admin", now);
        connection.recordSuccessfulTest(revision.getId(), now);
        connection.activate(revision.getId(), now);
        Organization organization = mock(Organization.class);
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        when(connections.findByPublicHandle(connection.getPublicHandle())).thenReturn(Optional.of(connection));
        when(revisions.findByConnectionIdAndId(connection.getId(), revision.getId())).thenReturn(Optional.of(revision));
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(protocol.authorizationUri(any(), anyString(), anyString()))
                .thenAnswer(invocation -> URI.create("https://accounts.feishu.cn/authorize?state="
                        + invocation.getArgument(2)));
        nodeA = service();
        nodeB = service();
    }

    @AfterEach
    void clearRedis() {
        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
    }

    @Test
    void aStartedStateIsConsumedExactlyOnceAcrossNodes() {
        var started = nodeA.start(connection.getPublicHandle(), "/dashboard");
        String key = onlyTransactionKey();

        assertThat(redis.getExpire(key, TimeUnit.SECONDS)).isPositive();
        var consumed = nodeB.consume(stateFrom(key), started.browserBinding());
        assertThat(consumed.publicHandle()).isEqualTo(connection.getPublicHandle());
        assertThatThrownBy(() -> nodeA.consume(stateFrom(key), started.browserBinding()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anotherBrowserBindingCannotConsumeOrDeleteTheTransaction() {
        var started = nodeA.start(connection.getPublicHandle(), "/dashboard");
        String key = onlyTransactionKey();

        assertThatThrownBy(() -> nodeB.consume(stateFrom(key), "c".repeat(43)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(redis.hasKey(key)).isTrue();
        assertThat(nodeA.consume(stateFrom(key), started.browserBinding())).isNotNull();
        assertThat(redis.hasKey(key)).isFalse();
    }

    @Test
    void concurrentCallbacksAllowExactlyOneConsumer() throws Exception {
        var started = nodeA.start(connection.getPublicHandle(), "/dashboard");
        String state = stateFrom(onlyTransactionKey());
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (FeishuLoginStartService node : List.of(nodeA, nodeB)) {
                results.add(executor.submit(() -> {
                    ready.countDown();
                    go.await();
                    try {
                        node.consume(state, started.browserBinding());
                        return true;
                    } catch (IllegalStateException rejected) {
                        return false;
                    }
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            int successes = 0;
            for (Future<Boolean> result : results) {
                if (result.get(5, TimeUnit.SECONDS)) {
                    successes++;
                }
            }
            assertThat(successes).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void expiredTransactionIsRejected() throws Exception {
        var started = nodeA.start(connection.getPublicHandle(), "/dashboard");
        String key = onlyTransactionKey();
        redis.expire(key, 1, TimeUnit.MILLISECONDS);
        Thread.sleep(20);

        assertThatThrownBy(() -> nodeA.consume(stateFrom(key), started.browserBinding()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void twoTabsKeepIndependentTransactions() {
        var first = nodeA.start(connection.getPublicHandle(), "/dashboard");
        var second = nodeB.start(connection.getPublicHandle(), "/dashboard");
        Set<String> keys = redis.keys("skillhub:enterprise:feishu:transaction:*");
        assertThat(keys).hasSize(2);

        var firstState = stateFrom(keys.stream().filter(key -> redis.opsForValue().get(key)
                .contains(first.browserBinding())).findFirst().orElseThrow());
        var secondState = stateFrom(keys.stream().filter(key -> redis.opsForValue().get(key)
                .contains(second.browserBinding())).findFirst().orElseThrow());

        assertThat(nodeB.consume(firstState, first.browserBinding())).isNotNull();
        assertThat(nodeA.consume(secondState, second.browserBinding())).isNotNull();
    }

    private FeishuLoginStartService service() {
        return new FeishuLoginStartService(connections, revisions, organizations,
                mock(com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService.class),
                rollout, protocol, redis, new ObjectMapper());
    }

    private String onlyTransactionKey() {
        Set<String> keys = redis.keys("skillhub:enterprise:feishu:transaction:*");
        assertThat(keys).hasSize(1);
        return keys.iterator().next();
    }

    private static String stateFrom(String key) {
        return key.substring(key.lastIndexOf(':') + 1);
    }
}
