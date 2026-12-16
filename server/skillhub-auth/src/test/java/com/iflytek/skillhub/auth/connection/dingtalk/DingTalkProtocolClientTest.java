package com.iflytek.skillhub.auth.connection.dingtalk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.iflytek.skillhub.auth.connection.oidc.EnterpriseOidcProperties;

class DingTalkProtocolClientTest {
    private static final String APP_KEY = "dingaaaaaaaa";
    private HttpServer server;
    private String base;
    private final AtomicInteger corpTokenCalls = new AtomicInteger();
    private final AtomicInteger memberCalls = new AtomicInteger();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            String body = body(exchange);
            if (body.contains("\"clientId\":\"" + APP_KEY + "\"")
                    && body.contains("\"clientSecret\":\"secret-ok\"")
                    && body.contains("\"code\":\"code-ok\"")
                    && body.contains("\"grantType\":\"authorization_code\"")) {
                respond(exchange, 200, "{\"accessToken\":\"user-token\",\"refreshToken\":\"refresh\","
                        + "\"expireIn\":7200,\"corpId\":\"corp-1\"}");
            } else {
                respond(exchange, 400, "{\"code\":\"invalidClientIdOrSecret\"}");
            }
        });
        server.createContext("/token-http", exchange -> respond(exchange, 503, "{}"));
        server.createContext("/token-empty", exchange -> respond(exchange, 200, "{}"));
        server.createContext("/userinfo", exchange -> {
            if (!"user-token".equals(exchange.getRequestHeaders().getFirst("x-acs-dingtalk-access-token"))) {
                respond(exchange, 401, "{\"code\":\"invalidAuthentication\"}");
                return;
            }
            respond(exchange, 200, "{\"nick\":\"Alice\",\"avatarUrl\":\"https://avatar.example/a.png\","
                    + "\"mobile\":\"13000000000\",\"openId\":\"open-1\",\"unionId\":\"union-1\","
                    + "\"email\":\"alice@example.test\",\"stateCode\":\"86\"}");
        });
        server.createContext("/userinfo-missing", exchange -> respond(exchange, 200, "{\"nick\":\"NoUnion\"}"));
        server.createContext("/userinfo-large", exchange -> respond(exchange, 200,
                "{\"nick\":\"" + "x".repeat(70_000) + "\"}"));
        server.createContext("/userinfo-bounds", exchange -> respond(exchange, 200,
                "{\"nick\":\"" + "x".repeat(200) + "\",\"avatarUrl\":\"javascript:alert(1)\","
                        + "\"unionId\":\"union-bounds\"}"));
        server.createContext("/corp-token", exchange -> {
            corpTokenCalls.incrementAndGet();
            String body = body(exchange);
            if (body.contains("\"appKey\":\"" + APP_KEY + "\"") && body.contains("\"appSecret\":\"secret-ok\"")) {
                respond(exchange, 200, "{\"accessToken\":\"corp-token\",\"expireIn\":7200}");
            } else {
                respond(exchange, 400, "{\"code\":\"invalidClientIdOrSecret\"}");
            }
        });
        server.createContext("/member", exchange -> {
            memberCalls.incrementAndGet();
            String query = exchange.getRequestURI().getRawQuery();
            String body = body(exchange);
            if (!"access_token=corp-token".equals(query)) {
                respond(exchange, 200, "{\"errcode\":400002,\"errmsg\":\"invalid token\"}");
                return;
            }
            if (body.contains("\"unionid\":\"union-1\"")) {
                respond(exchange, 200, "{\"errcode\":0,\"errmsg\":\"ok\","
                        + "\"result\":{\"contact_type\":0,\"userid\":\"user-1\"}}");
            } else if (body.contains("\"unionid\":\"external-1\"")) {
                respond(exchange, 200, "{\"errcode\":0,\"errmsg\":\"ok\","
                        + "\"result\":{\"contact_type\":1,\"userid\":\"user-2\"}}");
            } else {
                respond(exchange, 200, "{\"errcode\":60121,\"errmsg\":\"not found\"}");
            }
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private DingTalkConnectionConfiguration configuration() {
        return new DingTalkConnectionConfiguration(APP_KEY, base + "/authorize", base + "/token",
                base + "/userinfo", base + "/corp-token", base + "/member");
    }

    @Test
    void buildsAuthorizationUriWithOfficialParameters() {
        String uri = client().authorizationUri(configuration(), "https://hub.example/callback", "state 1").toString();

        assertThat(uri).startsWith(base + "/authorize?redirect_uri=https%3A%2F%2Fhub.example%2Fcallback");
        assertThat(uri).contains("&response_type=code", "&client_id=" + APP_KEY, "&scope=openid",
                "&state=state+1", "&prompt=consent");
    }

    @Test
    void exchangesCodeAndLoadsUserFactsWithCustomHeader() {
        var client = client();
        String accessToken = client.exchangeCode(configuration(), "secret-ok", "code-ok");
        var user = client.userInfo(configuration(), accessToken);

        assertThat(accessToken).isEqualTo("user-token");
        assertThat(user.unionId()).isEqualTo("union-1");
        assertThat(user.displayName()).isEqualTo("Alice");
        assertThat(user.avatarUrl()).isEqualTo("https://avatar.example/a.png");
        assertThat(user.toString()).isEqualTo("DingTalkUser[redacted]");
    }

    @Test
    void boundsDisplayNameAndRequiresHttpsAvatarUrl() {
        var user = client().userInfo(new DingTalkConnectionConfiguration(APP_KEY,
                null, base + "/token", base + "/userinfo-bounds", base + "/corp-token", base + "/member"), "user-token");

        assertThat(user.unionId()).isEqualTo("union-bounds");
        assertThat(user.displayName()).hasSize(128);
        assertThat(user.avatarUrl()).isNull();
    }

    @Test
    void rejectsRejectedTokenMissingUnionIdOversizedAndHttpFailures() {
        var client = client();
        assertThatThrownBy(() -> client.exchangeCode(configuration(), "secret-ok", "bad"))
                .isInstanceOf(DingTalkProtocolException.class).hasMessage("dingtalk_token_http");
        assertThatThrownBy(() -> client.exchangeCode(new DingTalkConnectionConfiguration(APP_KEY,
                null, base + "/token-empty", base + "/userinfo", base + "/corp-token", base + "/member"),
                "secret-ok", "code-ok"))
                .isInstanceOf(DingTalkProtocolException.class).hasMessage("dingtalk_token_rejected");
        assertThatThrownBy(() -> client.exchangeCode(new DingTalkConnectionConfiguration(APP_KEY,
                null, base + "/token-http", base + "/userinfo", base + "/corp-token", base + "/member"),
                "secret-ok", "code-ok"))
                .isInstanceOf(DingTalkProtocolException.class).hasMessage("dingtalk_token_http");
        assertThatThrownBy(() -> client.userInfo(new DingTalkConnectionConfiguration(APP_KEY,
                null, base + "/token", base + "/userinfo-missing", base + "/corp-token", base + "/member"), "user-token"))
                .isInstanceOf(DingTalkProtocolException.class).hasMessage("dingtalk_subject_missing");
        assertThatThrownBy(() -> client.userInfo(new DingTalkConnectionConfiguration(APP_KEY,
                null, base + "/token", base + "/userinfo-large", base + "/corp-token", base + "/member"), "user-token"))
                .isInstanceOf(DingTalkProtocolException.class).hasMessage("dingtalk_response_too_large");
        assertThatThrownBy(() -> client.userInfo(configuration(), "wrong-token"))
                .isInstanceOf(DingTalkProtocolException.class).hasMessage("dingtalk_userinfo_http");
    }

    @Test
    void verifiesEnterpriseMembershipUsingCachedCorpTokenAndContactType() {
        var client = client();
        client.verifyAppCredentials(configuration(), "secret-ok");
        assertThat(corpTokenCalls.get()).isEqualTo(1);

        client.verifyEnterpriseMember(configuration(), "secret-ok", "union-1", "org-1:connection-1:revision-1:1");
        client.verifyEnterpriseMember(configuration(), "secret-ok", "union-1", "org-1:connection-1:revision-1:1");
        assertThat(corpTokenCalls.get()).isEqualTo(2);
        assertThat(memberCalls.get()).isEqualTo(2);

        assertThatThrownBy(() -> client.verifyEnterpriseMember(configuration(), "secret-ok", "unknown-1", null))
                .isInstanceOf(DingTalkProtocolException.class).hasMessage("dingtalk_not_enterprise_member");
        assertThatThrownBy(() -> client.verifyEnterpriseMember(configuration(), "secret-ok", "external-1", null))
                .isInstanceOf(DingTalkProtocolException.class).hasMessage("dingtalk_not_enterprise_member");
        assertThatThrownBy(() -> client.verifyAppCredentials(configuration(), "wrong-secret"))
                .isInstanceOf(DingTalkProtocolException.class).hasMessage("dingtalk_app_credentials_http");

        int beforeRejection = corpTokenCalls.get();
        assertThatThrownBy(() -> client.verifyEnterpriseMember(configuration(), "secret-ok", "external-1",
                "org-1:connection-1:revision-1:1"))
                .isInstanceOf(DingTalkProtocolException.class).hasMessage("dingtalk_not_enterprise_member");
        client.verifyEnterpriseMember(configuration(), "secret-ok", "union-1", "org-1:connection-1:revision-1:1");
        assertThat(corpTokenCalls.get()).isEqualTo(beforeRejection);
    }

    private DingTalkProtocolClient client() {
        EnterpriseOidcProperties properties = new EnterpriseOidcProperties();
        properties.setPrivateHostAllowlist(java.util.Set.of("127.0.0.1"));
        return new DingTalkProtocolClient(properties);
    }

    private static String body(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
