package com.iflytek.skillhub.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Real browser-facing HTTP, session cookies, token clients, user info and PostgreSQL. Only the vendors are local fixtures. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "server.servlet.session.cookie.secure=false",
        "skillhub.identity.core.mode=ACTIVE", "skillhub.builtin-skills.enabled=false"
})
@ActiveProfiles("test")
@Testcontainers
@Execution(ExecutionMode.SAME_THREAD)
class PublicOAuthFlowIntegrationTest {
    private static final List<String> PROVIDERS = List.of("github", "gitlab", "feishu", "dingtalk");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient UPSTREAM = HttpClient.newHttpClient();
    private static Process reference;
    private static String upstream;
    private static String app;

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Autowired JdbcTemplate jdbc;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) throws IOException {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> true);

        Path script = Path.of("../../scripts/tests/feishu-reference-service.py");
        reference = new ProcessBuilder("python3", script.toString(), "--matrix")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        upstream = "http://127.0.0.1:" + Integer.parseInt(reference.inputReader().readLine());
        registry.add("skillhub.auth.github.api-base-url", () -> upstream + "/github");
        for (String provider : PROVIDERS) {
            String client = "spring.security.oauth2.client.registration." + provider + ".";
            String endpoints = "spring.security.oauth2.client.provider." + provider + ".";
            String base = upstream + "/" + provider;
            registry.add(client + "client-id", () -> provider + "-client");
            registry.add(client + "client-secret", () -> provider + "-fixture");
            registry.add(client + "redirect-uri", () -> "{baseUrl}/login/oauth2/code/{registrationId}");
            registry.add(endpoints + "authorization-uri", () -> base + "/authorize");
            registry.add(endpoints + "token-uri", () -> base + "/token");
            registry.add(endpoints + "user-info-uri", () -> base + "/userinfo");
        }
    }

    @BeforeAll
    static void seed(@LocalServerPort int port, @Autowired JdbcTemplate jdbc) throws IOException {
        app = "http://127.0.0.1:" + port;
        reference.outputWriter().write(port + "\n");
        reference.outputWriter().flush();
        jdbc.update("""
                INSERT INTO user_account (id, display_name, email) VALUES ('employee', 'Managed', 'reference@example.test');
                INSERT INTO organization (id, slug, display_name, created_by) VALUES ('org', 'acme', 'Acme', 'employee');
                INSERT INTO organization_membership (id, organization_id, user_id, status, source_type, display_name, primary_email)
                  VALUES ('member', 'org', 'employee', 'ACTIVE', 'SCIM', 'Managed', 'reference@example.test');
                INSERT INTO namespace (slug, display_name, type, created_by) VALUES ('acme-team', 'Team', 'TEAM', 'employee');
                INSERT INTO namespace_member (namespace_id, user_id, role)
                  SELECT id, 'employee', 'ADMIN' FROM namespace WHERE slug='acme-team'
                """);
    }

    @AfterAll
    static void stop() throws InterruptedException {
        UPSTREAM.close();
        if (reference != null) {
            reference.destroy();
            if (!reference.waitFor(3, TimeUnit.SECONDS)) reference.destroyForcibly();
        }
    }

    @ParameterizedTest(name = "{0} public authorization code")
    @CsvSource({
            "github,731007,731008,gitlab",
            "gitlab,731007,731008,github",
            "feishu,ou_mock_reference_user,ou_conflict,dingtalk",
            "dingtalk,union_reference,union_conflict,feishu"
    })
    void publicLogin(String provider, String subject, String conflict, String other) throws Exception {
        // A platform V2-only binding must fail closed in ACTIVE, even with OPEN admission.
        jdbc.update("""
                INSERT INTO login_connection (id, public_handle, scope_type, system_key, display_name, status, adapter_key)
                VALUES ('legacy-oauth-' || md5('skillhub:legacy-oauth:' || ?), ?, 'PLATFORM', ?, ?, 'ACTIVE', 'legacy-oauth')
                """, provider, "reference-" + provider, "legacy.oauth." + provider, provider);
        jdbc.update("""
                INSERT INTO external_identity (id, connection_id, issuer, subject_type, subject_value, user_id, status)
                SELECT ?, id, 'urn:skillhub:legacy-oauth', 'legacy-oauth-subject', ?, 'employee', 'ACTIVE'
                FROM login_connection WHERE system_key=?
                """, "conflict-" + provider, conflict, "legacy.oauth." + provider);
        var before = identities();
        try (HttpClient browser = browser()) {
            URI cancelled = authorize(browser, provider, "cancel");
            assertThat(parameter(cancelled, "error")).isEqualTo("access_denied");
            reject(browser, cancelled, "/access-denied", before);
            events(provider);
        }
        try (HttpClient browser = browser(); HttpClient foreign = browser()) {
            URI local = authorize(browser, provider, "success");
            URI wrong = authorize(foreign, other, "success");
            URI mixed = URI.create(local.toString().replace(parameter(local, "code"), parameter(wrong, "code")));
            reject(browser, mixed, "/login?returnTo=%2Fdashboard", before);
            events(provider, "invalid_grant");
        }
        try (HttpClient browser = browser()) {
            URI callback = authorize(browser, provider, "success");
            URI misrouted = URI.create(app + "/login/oauth2/code/" + other + "?" + callback.getRawQuery());
            reject(browser, misrouted, "/login?returnTo=%2Fdashboard", before);
            events(provider);
        }
        try (HttpClient browser = browser()) {
            reject(browser, authorize(browser, provider, "missing"), "/login?returnTo=%2Fdashboard", before);
            events(provider, "/token", "/userinfo");
        }
        try (HttpClient browser = browser()) {
            reject(browser, authorize(browser, provider, "conflict"), "/access-denied", before);
            successfulExchange(provider);
        }

        String first = null;
        for (int round = 0; round < 2; round++) {
            try (HttpClient browser = browser()) {
                URI callback = authorize(browser, provider, "success");
                HttpResponse<String> response = get(browser, callback);
                assertThat(response.statusCode()).isEqualTo(302);
                assertThat(redirect(response).equals(URI.create(app + "/dashboard"))).isTrue();
                successfulExchange(provider);
                HttpResponse<String> me = get(browser, URI.create(app + "/api/v1/auth/me"));
                assertThat(me.statusCode()).isEqualTo(200);
                JsonNode data = JSON.readTree(me.body()).path("data");
                String userId = data.path("userId").asText();
                assertThat(userId).isNotBlank().isNotEqualTo("employee");
                assertThat(data.path("oauthProvider").asText()).isEqualTo(provider);
                boolean verified = provider.equals("github") || provider.equals("gitlab");
                assertThat(data.path("email").asText()).isEqualTo(verified ? "reference@example.test" : "");
                if (first == null) first = userId;
                assertThat(userId).isEqualTo(first);
                assertThat(jdbc.queryForList("SELECT user_id FROM identity_binding WHERE provider_code=? AND subject=?",
                        String.class, provider, subject)).containsExactly(userId);
                assertThat(jdbc.queryForList("SELECT provider_code FROM identity_binding WHERE user_id=?",
                        String.class, userId)).containsExactly(provider);
                assertThat(jdbc.queryForList("""
                        SELECT n.slug FROM namespace_member m JOIN namespace n ON n.id=m.namespace_id
                        WHERE m.user_id=? AND NOT (n.created_by IS NOT DISTINCT FROM m.user_id AND m.role='OWNER')
                        """, String.class, userId)).containsExactly("global");
                assertThat(identities().get("enterprise")).isEqualTo(before.get("enterprise"));
                try (HttpClient replay = browser()) {
                    reject(replay, callback, null, identities());
                    events(provider);
                    URI fresh = authorize(replay, provider, "success");
                    URI spent = URI.create(fresh.toString().replace(parameter(fresh, "code"), parameter(callback, "code")));
                    reject(replay, spent, "/login?returnTo=%2Fdashboard", identities());
                    events(provider, "invalid_grant");
                }
            }
        }
    }

    private static HttpClient browser() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
    }

    private static HttpResponse<String> get(HttpClient client, URI url) throws Exception {
        return client.send(HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(10)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static URI redirect(HttpResponse<String> response) {
        return response.uri().resolve(response.headers().firstValue("Location").orElseThrow());
    }

    private static String parameter(URI uri, String name) {
        String value = UriComponentsBuilder.fromUri(uri).build(true).getQueryParams().getFirst(name);
        assertThat(value != null && !value.isBlank()).as("nonempty %s", name).isTrue();
        return value;
    }

    private static URI authorize(HttpClient browser, String provider, String scenario) throws Exception {
        HttpResponse<String> start = get(browser, URI.create(app + "/oauth2/authorization/" + provider + "?returnTo=%2Fdashboard"));
        assertThat(start.statusCode()).isEqualTo(302);
        URI authorization = redirect(start);
        assertThat(authorization.resolve(authorization.getPath()).toString()).isEqualTo(upstream + "/" + provider + "/authorize");
        // Never send the browser's SkillHub cookies to the provider, even on the same loopback host.
        HttpResponse<String> grant = get(UPSTREAM, URI.create(authorization + "&scenario=" + scenario));
        assertThat(grant.statusCode()).as("%s %s authorization", provider, scenario).isEqualTo(302);
        URI callback = redirect(grant);
        assertThat(callback.resolve(callback.getPath()).toString()).isEqualTo(app + "/login/oauth2/code/" + provider);
        assertThat(parameter(callback, "state").equals(parameter(authorization, "state"))).isTrue();
        if (!scenario.equals("cancel")) parameter(callback, "code");
        return callback;
    }

    private void reject(HttpClient browser, URI callback, String target, Map<String, Object> before) throws Exception {
        HttpResponse<String> result = get(browser, callback);
        if (target == null) {
            assertThat(result.statusCode()).isEqualTo(401);
        } else {
            assertThat(result.statusCode()).isEqualTo(302);
            assertThat(redirect(result).equals(URI.create(app + target))).as("safe failure redirect").isTrue();
        }
        String visible = result.body() + result.headers().firstValue("Location").orElse("");
        for (String privateValue : List.of("fixture-", "reference@example.test", "ou_mock_reference_user", "union_reference",
                "731007", "731008", "ou_conflict", "union_conflict", parameter(callback, "state"))) {
            assertThat(visible.contains(privateValue)).as("callback leaked private data").isFalse();
        }
        if (callback.getQuery().contains("code=")) assertThat(visible.contains(parameter(callback, "code"))).isFalse();
        assertThat(get(browser, URI.create(app + "/api/v1/auth/me")).statusCode()).isEqualTo(401);
        assertThat(identities()).isEqualTo(before);
    }

    private static void successfulExchange(String provider) throws Exception {
        if (provider.equals("github")) events(provider, "/token", "/userinfo", "/user/emails");
        else events(provider, "/token", "/userinfo");
    }

    private static void events(String provider, String... expected) throws Exception {
        HttpResponse<String> events = get(UPSTREAM, URI.create(upstream + "/" + provider + "/events"));
        assertThat(JSON.readValue(events.body(), String[].class)).containsExactly(expected);
    }

    // Compare committed rows without dumping raw account or identity data into a failing assertion.
    private Map<String, Object> identities() {
        return jdbc.queryForMap("""
                SELECT (SELECT md5(jsonb_agg(u ORDER BY id)::text) FROM user_account u) users,
                       (SELECT md5(jsonb_agg(b ORDER BY id)::text) FROM identity_binding b) bindings,
                       md5(jsonb_build_array(
                         (SELECT jsonb_agg(u) FROM user_account u WHERE id='employee'),
                         (SELECT jsonb_agg(m ORDER BY id) FROM organization_membership m),
                         (SELECT jsonb_agg(o ORDER BY id) FROM identity_session_origin o),
                         (SELECT jsonb_agg(e ORDER BY id) FROM external_identity e),
                         (SELECT jsonb_agg(m ORDER BY m.id) FROM namespace_member m JOIN namespace n ON m.namespace_id=n.id
                          WHERE n.slug = 'acme-team'))::text) enterprise
                """);
    }
}
