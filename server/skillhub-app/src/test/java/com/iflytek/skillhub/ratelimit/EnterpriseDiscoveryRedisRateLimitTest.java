package com.iflytek.skillhub.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
class EnterpriseDiscoveryRedisRateLimitTest {
    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @Test
    void twoApplicationNodesShareOneAtomicClientBudget() throws Exception {
        var first = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        var second = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        first.afterPropertiesSet();
        second.afterPropertiesSet();
        try (var workers = Executors.newFixedThreadPool(12)) {
            var nodes = List.of(node(first), node(second));
            var ready = new CountDownLatch(12);
            var start = new CountDownLatch(1);
            var requests = new ArrayList<Future<Boolean>>();
            String key = "ratelimit:enterprise-discovery:ip:192.0.2.1";
            for (int i = 0; i < 12; i++) {
                var node = nodes.get(i % nodes.size());
                requests.add(workers.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) throw new AssertionError("Missing start signal");
                    return node.tryAcquire(key, 4, 60);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            int accepted = 0;
            for (var request : requests) if (request.get(10, TimeUnit.SECONDS)) accepted++;
            assertThat(accepted).isEqualTo(4);
            assertThat(nodes.get(0).tryAcquire(key, 4, 60)).isFalse();
            assertThat(nodes.get(1).tryAcquire("ratelimit:enterprise-discovery:ip:192.0.2.2", 4, 60)).isTrue();
        } finally {
            second.destroy();
            first.destroy();
        }
    }

    private static RedisSlidingWindowRateLimiter node(LettuceConnectionFactory connection) {
        var limiter = new RedisSlidingWindowRateLimiter(new StringRedisTemplate(connection));
        limiter.init();
        return limiter;
    }
}
