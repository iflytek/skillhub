package com.iflytek.skillhub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.config.DirectoryProvisioningProperties;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.organization.DirectoryConnection;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionSecretHasher;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import jakarta.persistence.EntityManager;
import jakarta.servlet.http.Cookie;
import java.io.ByteArrayInputStream;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "skillhub.builtin-skills.enabled=false",
        "skillhub.bootstrap.admin.enabled=false",
        "skillhub.identity.directory.enabled=true",
        "skillhub.identity.directory.groups-enabled=true",
        "skillhub.identity.directory.max-group-members=2"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
@Testcontainers
class ScimGroupsIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @LocalServerPort int port;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entities;
    @Autowired TransactionTemplate transaction;
    @Autowired DirectoryProvisioningProperties properties;
    @MockitoBean ObjectStorageService storage;
    @MockitoBean SearchRebuildService searchRebuild;
    @MockitoSpyBean AuditLogService audit;

    @Test
    void discoversAndPagesGroupsWithoutUsingDisplayNamesAsIdentity() throws Exception {
        Fixture fixture = fixture();
        Connection connection = fixture.primary();
        assertThat(body(call(connection, "GET", "/ResourceTypes", null, null, 200)).toString()).contains("/Groups");
        assertThat(body(call(connection, "GET", "/Schemas", null, null, 200)).toString()).contains("2.0:Group");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM directory_scim_receipt WHERE directory_connection_id=?",
                Integer.class, connection.id())).isZero();

        var original = call(connection, "POST", "/Groups", group("upstream-1", "Team"), null, 201);
        assertThat(jdbc.queryForObject("SELECT http_status FROM directory_scim_receipt WHERE directory_connection_id=?",
                Integer.class, connection.id())).isEqualTo(201);
        String id = body(original).path("id").asText();
        assertThat(original.getHeader("Location")).endsWith("/Groups/" + id);
        assertThat(original.getHeader("ETag")).isEqualTo(body(original).path("meta").path("version").asText());
        String path = "/Groups/" + id;
        var renamed = call(connection, "PUT", path, group(null, "Ops"), original.getHeader("ETag"), 200);

        var replay = call(connection, "POST", "/Groups", group("upstream-1", "Team"), null, 200);
        assertThat(body(replay).path("id").asText()).isEqualTo(id);
        assertThat(body(replay).path("displayName").asText()).isEqualTo("Ops");
        assertThat(replay.getHeader("ETag")).isEqualTo(renamed.getHeader("ETag"));
        assertThat(getList(connection, 1, 0, "externalId eq \"upstream-1\"").path("totalResults").asInt())
                .isEqualTo(1);

        var first = body(call(connection, "POST", "/Groups", group(null, "Ops"), null, 201));
        var second = body(call(connection, "POST", "/Groups", group(null, "Ops"), null, 201));
        assertThat(first.path("id").asText()).isNotEqualTo(second.path("id").asText());
        assertThat(first.has("externalId")).isFalse();

        Set<String> seen = new HashSet<>();
        for (int index = 1; index <= 4; index++) {
            JsonNode page = getList(connection, index, 1, "displayName eq \"OPS\"");
            assertThat(page.path("totalResults").asInt()).isEqualTo(3);
            for (JsonNode item : page.path("Resources")) {
                assertThat(item.has("members")).isFalse();
                assertThat(seen.add(item.path("id").asText())).isTrue();
            }
        }
        assertThat(seen).containsExactlyInAnyOrder(id, first.path("id").asText(), second.path("id").asText());

        call(connection, "DELETE", path, null, original.getHeader("ETag"), 412);
        call(connection, "DELETE", path, null, renamed.getHeader("ETag"), 204);
        call(connection, "GET", path, null, null, 404);
        call(connection, "POST", "/Groups", group("upstream-1", "Team"), null, 409);
        assertThat(getList(connection, 1, 0, "externalId eq \"upstream-1\"").path("Resources").isEmpty()).isTrue();
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM directory_group WHERE id = ?",
                Boolean.class, id)).isTrue();
    }

    @Test
    void keepsEdgesConnectionScopedAndClearsDeletedUserWhenGroupsAreDisabled() throws Exception {
        Fixture fixture = fixture();
        Connection connection = fixture.primary();
        String user = user(connection);
        String second = user(connection);
        String foreign = user(fixture.sibling());
        String outsider = user(fixture.outsider());
        var group = call(connection, "POST", "/Groups", group("a", "ORG_OWNER", user), null, 201);
        String groupId = body(group).path("id").asText();
        String path = "/Groups/" + groupId;
        String version = group.getHeader("ETag");
        assertThat(jdbc.queryForObject("SELECT user_id FROM organization_membership WHERE id = ?",
                String.class, user)).isNull();

        mvc.perform(request(HttpMethod.GET, connection.base() + "/Groups")).andExpect(status().isUnauthorized());
        call(fixture.sibling(), "GET", path, null, null, 404);
        call(fixture.outsider(), "GET", path, null, null, 404);
        String sameExternalId = body(call(fixture.sibling(), "POST", "/Groups", group("a", "Other"), null, 201))
                .path("id").asText();
        assertThat(sameExternalId).isNotEqualTo(groupId);
        mvc.perform(request(HttpMethod.GET, fixture.sibling().base() + "/Groups")
                        .header("Authorization", "Bearer " + connection.token()))
                .andExpect(status().isUnauthorized());

        for (String invalid : List.of(foreign, outsider, fixture.manualMember(), UUID.randomUUID().toString())) {
            var failure = call(connection, "PATCH", path, patch("""
                    {"op":"replace","path":"displayName","value":"must roll back"},
                    {"op":"add","path":"members","value":[{"value":"%s"}]}
                    """.formatted(invalid)), version, 400);
            assertThat(body(failure).path("scimType").asText()).isEqualTo("invalidValue");
        }
        call(connection, "PATCH", path, patch("""
                {"op":"add","path":"members","value":[{"value":"%s","type":"Group"}]}
                """.formatted(groupId)), version, 400);
        assertThat(call(connection, "GET", path, null, null, 200).getHeader("ETag")).isEqualTo(version);
        assertThat(memberIds(connection, path)).containsExactly(user);
        assertThat(body(call(connection, "GET", path, null, null, 200)).path("displayName").asText())
                .isEqualTo("ORG_OWNER");

        var replay = call(connection, "PATCH", path,
                patch("""
                        {"op":"add","value":{"members":[{"value":"%s"}]}}
                        """.formatted(user)), version, 200);
        assertThat(replay.getHeader("ETag")).isEqualTo(version);
        var replaced = call(connection, "PATCH", path, patch("""
                {"op":"replace","path":"members","value":[{"value":"%s"},{"value":"%s"}]}
                """.formatted(user, second)), version, 200);
        assertThat(memberIds(connection, path)).containsExactlyInAnyOrder(user, second);
        var removed = call(connection, "PATCH", path, patch("""
                {"op":"remove","path":"members[value eq \\"%s\\"]"}
                """.formatted(second)), replaced.getHeader("ETag"), 200);
        assertThat(memberIds(connection, path)).containsExactly(user);
        assertThat(removed.getHeader("ETag")).isNotEqualTo(version);

        var addedAgain = call(connection, "PATCH", path, patch("""
                {"op":"Add","path":"members","value":[{"value":"%s"}]}
                """.formatted(second)), removed.getHeader("ETag"), 200);
        var removedAgain = call(connection, "PATCH", path, patch("""
                {"op":"Remove","path":"members","value":[{"$ref":null,"value":"%s"}]}
                """.formatted(second)), addedAgain.getHeader("ETag"), 200);
        assertThat(memberIds(connection, path)).containsExactly(user);
        var invalidRemoval = call(connection, "PATCH", path, patch("""
                {"op":"Remove","path":"members","value":null}
                """), removedAgain.getHeader("ETag"), 400);
        assertThat(body(invalidRemoval).path("scimType").asText()).isEqualTo("invalidValue");
        assertThat(memberIds(connection, path)).containsExactly(user);

        call(connection, "PATCH", "/Users/" + user, patch("""
                {"op":"replace","path":"active","value":false}
                """), null, 200);
        assertThat(memberIds(connection, path)).containsExactly(user);
        call(connection, "PATCH", "/Users/" + user, patch("""
                {"op":"replace","path":"active","value":true}
                """), null, 200);
        assertThat(memberIds(connection, path)).containsExactly(user);

        properties.setGroupsEnabled(false);
        try {
            assertThat(body(call(connection, "GET", "/ResourceTypes", null, null, 200)).toString())
                    .doesNotContain("/Groups");
            assertThat(body(call(connection, "GET", "/Schemas", null, null, 200)).toString())
                    .doesNotContain("2.0:Group");
            call(connection, "GET", path, null, null, 404);
            call(connection, "GET", "/Users/" + user, null, null, 200);
            call(connection, "DELETE", "/Users/" + user, null, null, 204);
        } finally {
            properties.setGroupsEnabled(true);
        }
        assertThat(memberIds(connection, path)).isEmpty();
        call(connection, "DELETE", "/Users/" + user, null, null, 204);
        properties.setOrganizationAllowlist(Set.of(fixture.outsider().organization()));
        try {
            assertThat(body(call(connection, "GET", "/ResourceTypes", null, null, 200)).toString())
                    .doesNotContain("/Groups");
            call(connection, "GET", path, null, null, 403);
        } finally {
            properties.setOrganizationAllowlist(Set.of(connection.organization(), fixture.outsider().organization()));
        }
        assertThat(call(connection, "GET", path, null, null, 200).getHeader("ETag"))
                .isNotEqualTo(removedAgain.getHeader("ETag"));
        call(connection, "PATCH", path, patch("""
                {"op":"add","path":"members","value":[{"value":"%s"}]}
                """.formatted(user)), null, 400);
        assertThat(jdbc.queryForObject("SELECT status FROM organization_membership WHERE id = ?",
                String.class, fixture.manualMember())).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForList("SELECT role FROM namespace_member WHERE namespace_id = ?",
                String.class, fixture.namespaceId())).containsExactly("MEMBER");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM organization_role_binding WHERE organization_id = ?",
                Long.class, connection.organization())).isZero();
        assertThat(jdbc.queryForList("""
                SELECT detail_json::text FROM audit_log
                WHERE organization_id = ? AND target_ref = ? AND actor_user_id IS NULL
                """, String.class, connection.organization(), groupId)).hasSize(5).allSatisfy(detail ->
                assertThat(detail).contains(connection.id(), "SCIM").doesNotContain(connection.token(), "ORG_OWNER"));
    }

    @Test
    void enforcesLimitsAndRollsBackWhenAuditCannotBeWritten() throws Exception {
        Fixture fixture = fixture();
        Connection connection = fixture.primary();
        String user = user(connection);
        String other = user(connection);
        String third = user(connection);
        call(connection, "POST", "/Groups", group("too-many", "Team", user, other, third), null, 400);
        call(connection, "POST", "/Groups", "{", null, 400);
        call(connection, "POST", "/Groups", group(null, "Team") + "{}", null, 400);
        int limit = properties.getMaxRequestBytes();
        String oversized = " ".repeat(limit + 1);
        call(connection, "POST", "/Groups", oversized, null, 413);
        byte[] oversizedBytes = new byte[limit + 1];
        var publisher = HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(oversizedBytes));
        assertThat(publisher.contentLength()).isEqualTo(-1);
        var chunked = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + connection.base() + "/Groups"))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + connection.token())
                .header("Content-Type", ScimGroupController.SCIM_JSON)
                .POST(publisher).build();
        try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            var response = client.send(chunked, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(413);
            assertThat(mapper.readTree(response.body()).path("status").asText()).isEqualTo("413");
        }
        mvc.perform(authenticated(connection, "GET", "/Groups").param("count", "101"))
                .andExpect(status().isBadRequest());
        mvc.perform(authenticated(connection, "GET", "/Groups").param("startIndex", "n/a"))
                .andExpect(status().isBadRequest());
        mvc.perform(authenticated(connection, "GET", "/Groups").param("filter", "displayName co \"Ops\""))
                .andExpect(status().isBadRequest());

        var group = call(connection, "POST", "/Groups", group("keep", "Team", user), null, 201);
        String path = "/Groups/" + body(group).path("id").asText();
        String version = group.getHeader("ETag");
        call(connection, "PATCH", path, patch(String.join(",", java.util.Collections.nCopies(33,
                "{\"op\":\"replace\",\"path\":\"displayName\",\"value\":\"Too many\"}"))), version, 400);
        call(connection, "PATCH", path, patch("""
                {"op":"add","path":"members","value":[{"value":"%s"},{"value":"%s"}]}
                """.formatted(other, third)), version, 400);
        doThrow(new IllegalStateException("Fixture audit write failed")).when(audit)
                .recordOrganizationAdministration(isNull(), eq("DIRECTORY_GROUP_UPDATED"), eq(connection.organization()),
                        any(), any(), any());
        try {
            var failure = call(connection, "PUT", path, group(null, "Changed", other), version, 500);
            assertThat(body(failure).path("status").asText()).isEqualTo("500");
            assertThat(failure.getContentType()).startsWith(ScimGroupController.SCIM_JSON);
            assertThat(body(failure).toString()).doesNotContain("Fixture audit write failed", "Changed");
        } finally {
            reset(audit);
        }
        assertThat(memberIds(connection, path)).containsExactly(user);
        assertThat(call(connection, "GET", path, null, null, 200).getHeader("ETag")).isEqualTo(version);
        doThrow(new IllegalStateException("Fixture audit write failed")).when(audit)
                .recordOrganizationAdministration(isNull(), eq("DIRECTORY_USER_DEPROVISIONED"),
                        eq(connection.organization()), eq(user), any(), any());
        try {
            try (var client = HttpClient.newHttpClient()) {
                var failed = send(client, connection, "DELETE", "/Users/" + user, null, null);
                assertThat(failed.statusCode()).isEqualTo(500);
                assertThat(failed.headers().firstValue("Content-Type").orElseThrow())
                        .startsWith(ScimGroupController.SCIM_JSON);
                assertThat(mapper.readTree(failed.body()).path("status").asText()).isEqualTo("500");
                assertThat(failed.body()).doesNotContain("Fixture audit write failed");
            }
        } finally {
            reset(audit);
        }
        assertThat(body(call(connection, "GET", "/Users/" + user, null, null, 200)).path("active").asBoolean()).isTrue();
        assertThat(memberIds(connection, path)).containsExactly(user);
        assertThat(call(connection, "GET", path, null, null, 200).getHeader("ETag")).isEqualTo(version);
    }

    @Test
    void serializesConcurrentWritersWithTheSameVersion() throws Exception {
        Connection connection = fixture().primary();
        var members = jdbc.queryForList("""
                INSERT INTO organization_membership (id, organization_id, status, source_type, source_id)
                SELECT md5(? || ':' || sequence), ?, 'PROVISIONED', 'DIRECTORY', ? || ':' || sequence
                  FROM generate_series(1, 1000) AS sequence
                RETURNING id
                """, String.class, connection.id(), connection.organization(), connection.id()).toArray(String[]::new);
        properties.setMaxGroupMembers(1_000);
        try {
            var group = call(connection, "POST", "/Groups", group("concurrent", "Original", members), null, 201);
            String groupId = body(group).path("id").asText();
            String path = "/Groups/" + groupId;
            String version = group.getHeader("ETag");
            assertThat(memberIds(connection, path)).hasSize(1_000);
            assertConcurrentReplaces(connection, path, version, members);

            assertThat(body(call(connection, "GET", path, null, null, 200)).path("displayName").asText())
                    .isEqualTo("First");
            assertThat(memberIds(connection, path)).containsExactlyInAnyOrder(members);
            assertThat(jdbc.queryForObject("SELECT revision FROM directory_group WHERE id = ?", Long.class, groupId))
                    .isEqualTo(1L);
        } finally {
            properties.setMaxGroupMembers(2);
        }
    }

    private void assertConcurrentReplaces(Connection connection, String path, String version, String[] members)
            throws Exception {
        var firstReachedAudit = new CountDownLatch(1);
        var allowCommit = new CountDownLatch(1);
        doAnswer(invocation -> {
            firstReachedAudit.countDown();
            assertThat(allowCommit.await(10, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(audit).recordOrganizationAdministration(isNull(), eq("DIRECTORY_GROUP_UPDATED"),
                eq(connection.organization()), any(), any(), any());
        try (var executor = Executors.newFixedThreadPool(2)) {
            try {
                var first = executor.submit(() -> replaceStatus(connection, path, version, group(null, "First", members)));
                assertThat(firstReachedAudit.await(5, TimeUnit.SECONDS)).isTrue();
                var second = executor.submit(() -> replaceStatus(connection, path, version, group(null, "Second", members)));
                try {
                    awaitDirectoryLockWait();
                } finally {
                    allowCommit.countDown();
                }
                assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(200);
                assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(412);
            } finally {
                allowCommit.countDown();
            }
        } finally {
            reset(audit);
        }
    }

    @Test
    void userDeleteAndGroupAddCannotLeaveADeprovisionedMemberEdge() throws Exception {
        Connection connection = fixture().primary();
        String user = user(connection);
        var group = call(connection, "POST", "/Groups", group(null, "Team"), null, 201);
        String path = "/Groups/" + body(group).path("id").asText();
        String patch = patch("""
                {"op":"add","path":"members","value":[{"value":"%s"}]}
                """.formatted(user));
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var deletion = executor.submit(() -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return call(connection, "DELETE", "/Users/" + user, null, null, 204);
            });
            var update = executor.submit(() -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return mvc.perform(authenticated(connection, "PATCH", path)
                        .contentType(ScimGroupController.SCIM_JSON).content(patch)).andReturn().getResponse().getStatus();
            });
            start.countDown();
            deletion.get(10, TimeUnit.SECONDS);
            assertThat(update.get(10, TimeUnit.SECONDS)).isIn(200, 400);
        }
        assertThat(memberIds(connection, path)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT status FROM organization_membership WHERE id = ?",
                String.class, user)).isEqualTo("DEPROVISIONED");
    }

    @Test
    void reusesOneCookieJarAcrossDirectoryWritesWithoutEstablishingABrowserSession() throws Exception {
        Connection connection = fixture().primary();
        var cookies = new CookieManager();
        try (var client = HttpClient.newBuilder().cookieHandler(cookies).build()) {
            assertThat(send(client, connection, "GET", "/ServiceProviderConfig", null, null).statusCode())
                    .isEqualTo(200);
            for (int i = 0; i < 2; i++) {
                String profile = """
                        {"externalId":"batch-%1$d","userName":"member-%1$d@example.test"}
                        """.formatted(i);
                var user = send(client, connection, "POST", "/Users", profile, null);
                assertThat(user.statusCode()).isEqualTo(201);
                String id = mapper.readTree(user.body()).get("id").asText();
                String userPath = "/Users/" + id;
                var group = send(client, connection, "POST", "/Groups", group("batch-" + i, "Team " + i, id), null);
                assertThat(group.statusCode()).isEqualTo(201);
                String groupPath = "/Groups/" + mapper.readTree(group.body()).get("id").asText();
                var renamed = send(client, connection, "PUT", groupPath, group(null, "Renamed " + i, id), null);
                assertThat(renamed.statusCode()).isEqualTo(200);
                assertThat(mapper.readTree(renamed.body()).path("displayName").asText()).isEqualTo("Renamed " + i);
                var suspended = send(client, connection, "PATCH", userPath,
                        patch("{\"op\":\"replace\",\"path\":\"active\",\"value\":false}"), null);
                assertThat(suspended.statusCode()).isEqualTo(200);
                assertThat(mapper.readTree(suspended.body()).get("active").booleanValue()).isFalse();
                var restored = send(client, connection, "PUT", userPath, profile, null);
                assertThat(restored.statusCode()).isEqualTo(200);
                assertThat(mapper.readTree(restored.body()).get("active").booleanValue()).isTrue();
                assertThat(send(client, connection, "DELETE", groupPath, null, null).statusCode()).isEqualTo(204);
                assertThat(send(client, connection, "DELETE", userPath, null, null).statusCode()).isEqualTo(204);
                assertThat(send(client, connection, "GET", groupPath, null, null).statusCode()).isEqualTo(404);
                var removed = send(client, connection, "GET", userPath, null, null);
                assertThat(removed.statusCode()).isEqualTo(200);
                assertThat(mapper.readTree(removed.body()).get("active").booleanValue()).isFalse();
                assertThat(jdbc.queryForObject("SELECT status FROM organization_membership WHERE id = ?",
                        String.class, id)).isEqualTo("DEPROVISIONED");
                assertThat(cookies.getCookieStore().getCookies()).isEmpty();
            }
        }
    }

    @Test
    void browserCookiesNeitherAuthenticateNorInterfereWithDirectoryWrites() throws Exception {
        Fixture fixture = fixture();
        Connection connection = fixture.primary();
        var browser = new PlatformPrincipal("browser", "Owner", "owner@example.test", null, "local", Set.of("SUPER_ADMIN"));
        var session = new org.springframework.mock.web.MockHttpSession();
        session.setAttribute("platformPrincipal", browser);
        String originalId = session.getId();
        Cookie[] cookies = {new Cookie("SESSION", originalId), new Cookie("XSRF-TOKEN", "old-csrf")};
        String path = connection.base() + "/Groups";
        String body = group("coexisting", "Browser cookies");
        mvc.perform(request(HttpMethod.POST, path).session(session).cookie(cookies)
                        .contentType(ScimGroupController.SCIM_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(request(HttpMethod.POST, path).session(session).cookie(cookies)
                        .header("Authorization", "Bearer " + fixture.sibling().token())
                        .contentType(ScimGroupController.SCIM_JSON).content(body))
                .andExpect(status().isUnauthorized());
        var result = mvc.perform(authenticated(connection, "POST", "/Groups").session(session).cookie(cookies)
                        .with(req -> {
                            req.setRequestedSessionId(originalId);
                            req.setRequestedSessionIdValid(true);
                            return req;
                        })
                        .contentType(ScimGroupController.SCIM_JSON).content(body))
                .andExpect(status().isCreated()).andReturn();
        assertThat(result.getRequest().getAttribute("userId")).isNull();
        assertThat(result.getResponse().getHeaders("Set-Cookie")).isEmpty();
        assertThat(session.getId()).isEqualTo(originalId);
        assertThat(session.getAttribute("platformPrincipal")).isSameAs(browser);
        mvc.perform(request(HttpMethod.POST, "/api/v1/organizations").session(session).cookie(cookies)
                        .contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void syncsUsersAndGroupsThroughTheRunningHttpServer() throws Exception {
        Fixture fixture = fixture();
        Connection connection = fixture.primary();
        try (var client = HttpClient.newBuilder().cookieHandler(new CookieManager()).build()) {
            var createdUser = send(client, connection, "POST", "/Users",
                    "{\"externalId\":\"directory-person\",\"userName\":\"person@example.test\"}", null);
            assertThat(createdUser.statusCode()).isEqualTo(201);
            String user = mapper.readTree(createdUser.body()).path("id").asText();
            String create = group("team", "Directory team", user);
            var createdGroup = send(client, connection, "POST", "/Groups", create, null);
            assertThat(createdGroup.statusCode()).isEqualTo(201);
            String path = "/Groups/" + mapper.readTree(createdGroup.body()).path("id").asText();
            String initialVersion = createdGroup.headers().firstValue("ETag").orElseThrow();
            assertThat(send(client, fixture.sibling(), "GET", path, null, null).statusCode()).isEqualTo(404);
            assertThat(send(client, connection, "POST", "/Groups", create, null).statusCode()).isEqualTo(200);
            assertThat(send(client, connection, "DELETE", "/Users/" + user, null, null).statusCode()).isEqualTo(204);
            var changed = send(client, connection, "GET", path, null, null);
            assertThat(changed.statusCode()).isEqualTo(200);
            assertThat(changed.headers().firstValue("ETag").orElseThrow()).isNotEqualTo(initialVersion);
            assertThat(mapper.readTree(changed.body()).path("members").isEmpty()).isTrue();
            assertThat(send(client, connection, "DELETE", path, null, initialVersion).statusCode()).isEqualTo(412);
            String remaining = user(connection);
            assertThat(send(client, connection, "PUT", path, group(null, "Directory team", remaining), null)
                    .statusCode()).isEqualTo(200);
            var cleared = send(client, connection, "PATCH", path,
                    patch("{\"op\":\"remove\",\"path\":\"members\"}"), null);
            assertThat(cleared.statusCode()).isEqualTo(200);
            assertThat(mapper.readTree(cleared.body()).path("members").isEmpty()).isTrue();
        }
    }

    private HttpResponse<String> send(
            HttpClient client, Connection connection, String method, String path, String json, String version
    ) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + connection.base() + path))
                .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + connection.token())
                .header("Accept", ScimGroupController.SCIM_JSON);
        if (version != null) {
            request.header("If-Match", version);
        }
        if (json == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", ScimGroupController.SCIM_JSON)
                    .method(method, HttpRequest.BodyPublishers.ofString(json));
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private int replaceStatus(Connection connection, String path, String version, String body) throws Exception {
        return mvc.perform(authenticated(connection, "PUT", path)
                .contentType(ScimGroupController.SCIM_JSON).content(body).header("If-Match", version))
                .andReturn().getResponse().getStatus();
    }

    private void awaitDirectoryLockWait() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            boolean waiting = Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM pg_stat_activity
                        WHERE datname = current_database() AND wait_event_type = 'Lock'
                          AND query LIKE '%directory_connection%' AND pid <> pg_backend_pid()
                    )
                    """, Boolean.class));
            if (waiting) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Second request did not wait on the directory connection lock");
    }

    private Fixture fixture() {
        Fixture fixture = transaction.execute(ignored -> {
            String owner = "fixture-" + UUID.randomUUID();
            Instant now = Instant.now();
            entities.persist(new UserAccount(owner, owner, owner + "@example.test", ""));
            entities.flush();
            Organization organization = Organization.create("scim-" + UUID.randomUUID(), "SCIM fixture", owner, now);
            Organization outside = Organization.create("scim-" + UUID.randomUUID(), "Other SCIM fixture", owner, now);
            entities.persist(organization);
            entities.persist(outside);
            entities.flush();
            var manual = OrganizationMembership.provisioned(organization.getId(), MembershipSourceType.MANUAL,
                    "manual-" + owner, owner, owner + "@example.test", now);
            manual.activate(owner, now);
            entities.persist(manual);
            var namespace = new Namespace("scim-" + UUID.randomUUID(), "Existing namespace", owner);
            entities.persist(namespace);
            entities.persist(new NamespaceMember(namespace.getId(), owner, NamespaceRole.MEMBER));
            return new Fixture(connection(organization, owner, now), connection(organization, owner, now),
                    connection(outside, owner, now), manual.getId(), namespace.getId());
        });
        properties.setOrganizationAllowlist(Set.of(fixture.primary().organization(), fixture.outsider().organization()));
        return fixture;
    }

    private Connection connection(Organization organization, String owner, Instant now) {
        String token = UUID.randomUUID().toString();
        var connection = DirectoryConnection.create(organization.getId(), owner,
                DirectoryConnectionSecretHasher.hash(token), "fixture", now);
        connection.activate(now);
        entities.persist(connection);
        return new Connection(organization.getId(), connection.getId(), token);
    }

    private String user(Connection connection) throws Exception {
        String externalId = UUID.randomUUID().toString();
        var user = call(connection, "POST", "/Users", """
                {"externalId":"%s","userName":"%s@example.test"}
                """.formatted(externalId, externalId), null, 201);
        return body(user).path("id").asText();
    }

    private JsonNode getList(Connection connection, int start, int count, String filter) throws Exception {
        return body(mvc.perform(authenticated(connection, "GET", "/Groups")
                .param("startIndex", Integer.toString(start)).param("count", Integer.toString(count))
                .param("filter", filter).param("excludedAttributes", "members"))
                .andExpect(status().isOk()).andReturn().getResponse());
    }

    private List<String> memberIds(Connection connection, String path) throws Exception {
        List<String> ids = new ArrayList<>();
        body(call(connection, "GET", path, null, null, 200)).path("members")
                .forEach(member -> ids.add(member.path("value").asText()));
        return ids;
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        return mapper.readTree(response.getContentAsByteArray());
    }

    private MockHttpServletResponse call(Connection connection, String method, String path, String json,
                                         String ifMatch, int expected) throws Exception {
        var request = authenticated(connection, method, path);
        if (json != null) {
            request.contentType(ScimGroupController.SCIM_JSON).content(json);
        }
        if (ifMatch != null) {
            request.header("If-Match", ifMatch);
        }
        return mvc.perform(request).andExpect(status().is(expected)).andReturn().getResponse();
    }

    private MockHttpServletRequestBuilder authenticated(Connection connection, String method, String path) {
        return request(HttpMethod.valueOf(method), connection.base() + path)
                .header("Authorization", "Bearer " + connection.token());
    }

    private String group(String externalId, String name, String... members) {
        var node = mapper.createObjectNode().put("displayName", name);
        if (externalId != null) {
            node.put("externalId", externalId);
        }
        var array = node.putArray("members");
        for (String member : members) {
            array.addObject().put("value", member);
        }
        return node.toString();
    }

    private String patch(String operations) {
        return "{\"schemas\":[\"urn:ietf:params:scim:api:messages:2.0:PatchOp\"],\"Operations\":[" + operations + "]}";
    }

    private record Fixture(
            Connection primary, Connection sibling, Connection outsider, String manualMember, Long namespaceId
    ) {}

    private record Connection(String organization, String id, String token) {
        String base() {
            return "/api/v1/organizations/" + organization + "/directory-connections/" + id + "/scim/v2";
        }
    }
}
