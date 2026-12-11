package com.iflytek.skillhub.search.postgres;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiscoveryCandidateFilterTest {
    @Test
    void usesReturnedPositionsAndIncludesThresholdBoundary() throws Exception {
        var provider = provider("[{\"index\":1,\"score\":-2},{\"index\":0,\"score\":0.5}]");
        try {
            var accepted = filter(provider).accepted("Translate captions", List.of("Subtitle translation", "Audio repair"));
            assertThat(accepted.stream().toArray()).containsExactly(0);
        } finally {
            provider.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "[{\"index\":0,\"score\":1},{\"index\":0,\"score\":1}]",
            "[{\"index\":1,\"score\":1},{\"index\":2,\"score\":1}]", "[{\"index\":0,\"score\":1},{\"index\":1}]"})
    void treatsIncompleteOrMisalignedInferenceAsUnavailable(String body) throws Exception {
        var provider = provider(body);
        try {
            assertThatThrownBy(() -> filter(provider).accepted("task", List.of("first", "second")))
                    .isInstanceOf(DiscoveryUnavailableException.class);
        } finally {
            provider.stop(0);
        }
    }

    @Test
    void rejectsNonLoopbackEndpoint() {
        assertThatThrownBy(() -> new DiscoveryCandidateFilter(new ObjectMapper(), URI.create("https://registry.example/rerank"), 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static DiscoveryCandidateFilter filter(HttpServer provider) {
        return new DiscoveryCandidateFilter(new ObjectMapper(), URI.create("http://127.0.0.1:" + provider.getAddress().getPort() + "/rerank"), 0.5);
    }

    private static HttpServer provider(String body) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/rerank", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        return server;
    }
}
