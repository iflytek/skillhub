package com.iflytek.skillhub.auth.connection.feishu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FeishuProtocolClientTest {

    private HttpServer server;
    private String base;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> respond(exchange, tokenHandler(exchange)));
        server.createContext("/userinfo", exchange -> respond(exchange, userInfoHandler(exchange)));
        server.createContext("/userinfo-missing", exchange -> respond(exchange,
                "{\"code\":0,\"data\":{\"tenant_key\":\"tk_a\"}}"));
        server.createContext("/userinfo-tenant", exchange -> respond(exchange,
                "{\"code\":0,\"data\":{\"open_id\":\"ou_1\",\"tenant_key\":\"tk_other\"}}"));
        server.createContext("/userinfo-large", exchange -> respond(exchange,
                "{\"code\":0,\"data\":{\"open_id\":\"ou_1\",\"tenant_key\":\"tk_a\",\"name\":\""
                        + "x".repeat(70_000) + "\"}}"));
        server.createContext("/open-apis/auth/v3/tenant_access_token/internal", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            boolean valid = body.contains("\"app_id\":\"cli_ab832b52a9389c17\"")
                    && body.contains("\"app_secret\":\"secret-ok\"");
            respond(exchange, valid
                    ? "{\"code\":0,\"tenant_access_token\":\"t-tenant\",\"expire\":7200}"
                    : "{\"code\":10014,\"msg\":\"invalid app_secret\"}");
        });
        server.createContext("/token-http", exchange -> {
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private String tokenHandler(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String marker = exchange.getRequestHeaders().getFirst("X-Test-Case");
        if ("http-error".equals(marker)) {
            exchange.sendResponseHeaders(500, -1);
            return null;
        }
        if (!body.contains("\"code\":\"code-ok\"") || !body.contains("\"client_secret\":\"secret-ok\"")) {
            return "{\"code\":1,\"msg\":\"invalid grant\"}";
        }
        return "{\"code\":0,\"access_token\":\"access-ok\",\"token_type\":\"Bearer\",\"expires_in\":7200}";
    }

    private String userInfoHandler(HttpExchange exchange) {
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        String marker = exchange.getRequestHeaders().getFirst("X-Test-Case");
        if (!"Bearer access-ok".equals(auth)) {
            return "{\"code\":1,\"msg\":\"bad token\"}";
        }
        if ("missing-subject".equals(marker)) {
            return "{\"code\":0,\"data\":{\"tenant_key\":\"tk_a\"}}";
        }
        if ("tenant-mismatch".equals(marker)) {
            return "{\"code\":0,\"data\":{\"open_id\":\"ou_1\",\"tenant_key\":\"tk_other\"}}";
        }
        return "{\"code\":0,\"data\":{\"open_id\":\"ou_1\",\"union_id\":\"on_1\",\"user_id\":\"u_1\","
                + "\"tenant_key\":\"tk_a\",\"name\":\"Employee\",\"enterprise_email\":\"employee@example.test\"}}";
    }

    private void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    private FeishuConnectionConfiguration configuration(List<String> tenants) {
        return new FeishuConnectionConfiguration("cli_ab832b52a9389c17", tenants,
                base + "/authorize", base + "/token", base + "/userinfo");
    }

    private FeishuProtocolClient client() {
        return new FeishuProtocolClient();
    }

    @Test
    void buildsAnAuthorizationUriWithEncodedParameters() {
        var uri = client().authorizationUri(configuration(List.of()),
                "http://127.0.0.1:18095/login/oauth2/code/feishu", "state value");

        assertThat(uri.toString())
                .startsWith(base + "/authorize?response_type=code&client_id=cli_ab832b52a9389c17")
                .contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A18095%2Flogin%2Foauth2%2Fcode%2Ffeishu")
                .contains("state=state+value");
    }

    @Test
    void exchangesCodeAndLoadsIdentityFacts() {
        var user = client().userInfo(configuration(List.of("tk_a")),
                client().exchangeCode(configuration(List.of()), "secret-ok", "code-ok", "http://callback"));

        assertThat(user.openId()).isEqualTo("ou_1");
        assertThat(user.tenantKey()).isEqualTo("tk_a");
        assertThat(user.email()).isEqualTo("employee@example.test");
        assertThat(user.displayName()).isEqualTo("Employee");
    }

    @Test
    void rejectsBusinessTokenErrorsAndHttpFailures() {
        assertThatThrownBy(() -> client().exchangeCode(configuration(List.of()), "secret-ok", "bad-code", "http://callback"))
                .isInstanceOf(FeishuProtocolException.class)
                .hasMessage("feishu_token_rejected");
    }

    @Test
    void rejectsMissingSubjectAndDisallowedTenant() {
        var client = client();
        var missing = new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of("tk_a"),
                base + "/authorize", base + "/token", base + "/userinfo-missing");
        assertThatThrownBy(() -> client.userInfo(missing, "access-ok"))
                .isInstanceOf(FeishuProtocolException.class)
                .hasMessage("feishu_subject_missing");
        var mismatch = new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of("tk_a"),
                base + "/authorize", base + "/token", base + "/userinfo-tenant");
        assertThatThrownBy(() -> client.userInfo(mismatch, "access-ok"))
                .isInstanceOf(FeishuProtocolException.class)
                .hasMessage("feishu_tenant_rejected");
    }

    @Test
    void rejectsResponsesLargerThanTheConfiguredBound() {
        var configuration = new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of("tk_a"),
                base + "/authorize", base + "/token", base + "/userinfo-large");
        assertThatThrownBy(() -> client().userInfo(configuration, "access-ok"))
                .isInstanceOf(FeishuProtocolException.class)
                .hasMessage("feishu_response_too_large");
    }

    @Test
    void probesAppCredentialsWithoutAUserSession() {
        client().verifyAppCredentials(configuration(List.of()), "secret-ok");
        assertThatThrownBy(() -> client().verifyAppCredentials(configuration(List.of()), "wrong-secret"))
                .isInstanceOf(FeishuProtocolException.class)
                .hasMessage("feishu_app_credentials_rejected");
    }

    @Test
    void surfacesTokenEndpointHttpFailures() {
        var configuration = new FeishuConnectionConfiguration("cli_ab832b52a9389c17", List.of(),
                base + "/authorize", base + "/token-http", base + "/userinfo");
        assertThatThrownBy(() -> client().exchangeCode(configuration, "secret-ok", "code-ok", "http://callback"))
                .isInstanceOf(FeishuProtocolException.class)
                .hasMessage("feishu_token_http");
    }
}
