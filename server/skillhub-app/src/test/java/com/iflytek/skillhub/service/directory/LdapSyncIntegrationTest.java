package com.iflytek.skillhub.service.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryIdentity;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Group;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Person;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Snapshot;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.dto.LdapSyncDtos.Batch;
import com.iflytek.skillhub.dto.LdapSyncDtos.BatchRow;
import com.iflytek.skillhub.dto.LdapSyncDtos.Change;
import com.iflytek.skillhub.dto.LdapSyncDtos.Context;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {
        "skillhub.builtin-skills.enabled=false", "skillhub.bootstrap.admin.enabled=false",
        "skillhub.scheduling.enabled=false", "skillhub.identity.ldap-sync.enabled=true",
        "skillhub.enterprise.secret-envelope.active-key-id=test-key",
        "skillhub.identity.ldap-sync.profiles.lab.organization-id=sync-test",
        "skillhub.identity.ldap-sync.profiles.lab.type=OPENLDAP",
        "skillhub.identity.ldap-sync.profiles.lab.authority=example",
        "skillhub.identity.ldap-sync.profiles.lab.url=ldaps://directory.example.test",
        "skillhub.identity.ldap-sync.profiles.lab.base-dn=ou=people,dc=example,dc=test"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
@Testcontainers
class LdapSyncIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());
    private static final String BASE = "/api/v1/organizations/sync-test/ldap-directory";
    private static final Person ALICE = new Person("7e2edbbb-e39b-4af8-bde3-c7c0632bb777", "alice", "Alice",
            "alice@example.test", null, null, false);
    private static final Person BOB = new Person("464b3abc-1da3-4359-a791-00518ad9cdc7", "bob", "Bob",
            "bob@example.test", null, null, false);
    private static final Snapshot PEOPLE = new Snapshot(List.of(ALICE, BOB), List.of(), 0, 0);
    private static final String CONFIG = """
            {"template":"lab","name":"Directory","baseDn":"ou=people,dc=example,dc=test",
             "bindDn":"cn=reader,dc=example,dc=test","loginAttribute":"uid","displayAttribute":"cn"}
            """;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("skillhub.enterprise.secret-envelope.keys", () -> "test-key:" +
                java.util.Base64.getEncoder().encodeToString(new byte[32]));
        for (String name : List.of("empty", "rotation", "signals", "retention")) {
            String profile = "skillhub.identity.ldap-sync.profiles." + name + ".";
            registry.add(profile + "organization-id", () -> name);
            registry.add(profile + "authority", () -> name);
            registry.add(profile + "url", () -> "ldaps://directory.example.test");
            registry.add(profile + "base-dn", () -> "ou=people,dc=example,dc=test");
            registry.add(profile + "type", () -> name.equals("signals") ? "ACTIVE_DIRECTORY" : "OPENLDAP");
        }
        registry.add("skillhub.identity.ldap-sync.profiles.signals.disable-attribute", () -> "userAccountControl");
        registry.add("skillhub.identity.ldap-sync.profiles.signals.group-base-dn", () -> "ou=groups,dc=example,dc=test");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate db;
    @Autowired LdapSyncRuns runs;
    @Autowired LdapBatchStore batches;
    @Autowired LdapSyncStore store;
    @MockitoBean LdapSyncReader reader;
    @MockitoBean ObjectStorageService storage;
    @MockitoBean SearchRebuildService searchRebuild;

    @BeforeEach
    void setup() {
        doReturn(new LdapDirectoryIdentity(ALICE.id(), ALICE.login(), ALICE.displayName(), ALICE.email()))
                .when(reader).lookup(any(), any(), eq("alice"));
        doReturn(PEOPLE).when(reader).read(any(), any());
    }

    private void organization(String org) {
        for (var role : List.of("IDENTITY_ADMIN", "LOGIN_SECRET_ADMIN", "ORG_AUDITOR")) {
            db.update("INSERT INTO user_account(id,display_name) VALUES (?,?) ON CONFLICT DO NOTHING", role, role);
            db.update("""
                    INSERT INTO organization(id,slug,display_name,created_by)
                    VALUES (?,?,'Test',?) ON CONFLICT DO NOTHING
                    """, org, org, role);
            db.update("""
                    INSERT INTO organization_membership(id,organization_id,user_id,status,source_type,source_id,activated_at)
                    VALUES (?, ?, ?, 'ACTIVE','MANUAL',?,now()) ON CONFLICT DO NOTHING
                    """, org + role, org, role, role);
            db.update("""
                    INSERT INTO organization_role_binding(id,organization_id,user_id,role,created_by)
                    VALUES (?,?,?,?,?) ON CONFLICT DO NOTHING
                    """, org + role, org, role, role, role);
        }
    }

    private String create(String name) throws Exception {
        organization(name);
        String base = BASE.replace("sync-test", name);
        String config = CONFIG.replace("lab", name);
        if (name.equals("signals")) {
            config = config.replace("uid", "sAMAccountName").replace("}",
                    ",\"groupBaseDn\":\"ou=groups,dc=example,dc=test\",\"memberAttribute\":\"member\"}");
        }
        String source = base + "/" + data(submit(base, "IDENTITY_ADMIN", config)).path("id").asText();
        data(submit(source + "/secret?version=1", "LOGIN_SECRET_ADMIN", "{\"password\":\"fixture-bind-value\"}"));
        return source;
    }

    private void checkAndActivate(String source, int version) throws Exception {
        data(submit(source + "/check?version=" + version, "IDENTITY_ADMIN", "{\"loginName\":\"alice\"}"));
        data(submit(source + "/activate?version=" + (version + 1), "IDENTITY_ADMIN", null));
    }

    @Test
    void completeEmptyReadDoesNotProveIdentityOrAllowActivation() throws Exception {
        String source = create("empty");
        doReturn(new Snapshot(List.of(), List.of(), 0, 0)).when(reader).read(any(), any());
        var check = data(submit(source + "/check?version=2", "IDENTITY_ADMIN", "{\"loginName\":\"\"}"));
        assertThat(check.path("diagnostic").asText()).isEqualTo("EMPTY_SCOPE");
        assertThat(check.at("/checks/PEOPLE").asText()).isEqualTo("PASSED");
        assertThat(check.at("/checks/IDENTITY").asText()).isEqualTo("UNVERIFIED");
        assertThat(check.path("verified").asBoolean(true)).isFalse();
        submit(source + "/activate?version=3", "IDENTITY_ADMIN", null).andExpect(status().isConflict());
    }

    @Test
    void credentialRotationRequiresRecheckButOnlyChangingTheSearchRootNeedsScopeApproval() throws Exception {
        String source = create("rotation");
        checkAndActivate(source, 2);
        String preview = source + "/preview";
        assertThat(data(submit(preview, "IDENTITY_ADMIN", null)).path("status").asText()).isEqualTo("READY");
        data(submit(source + "/suspend?version=4", "IDENTITY_ADMIN", null));
        data(submit(source + "/secret?version=5", "LOGIN_SECRET_ADMIN", "{\"password\":\"rotated-fixture\"}"));
        submit(source + "/activate?version=6", "IDENTITY_ADMIN", null).andExpect(status().isConflict());
        checkAndActivate(source, 6);
        assertThat(data(submit(preview, "IDENTITY_ADMIN", null)).path("status").asText()).isEqualTo("READY");
        data(submit(source + "/suspend?version=8", "IDENTITY_ADMIN", null));
        data(submit(source + "/configure?version=9", "IDENTITY_ADMIN",
                CONFIG.replace("lab", "rotation").replace("ou=people", "ou=staff,ou=people")));
        checkAndActivate(source, 10);
        var narrowed = data(submit(preview, "IDENTITY_ADMIN", null));
        assertThat(narrowed.path("status").asText()).isEqualTo("SCOPE_CHANGED");
        data(submit(source + "/approve-scope?version=12", "IDENTITY_ADMIN",
                mapper.writeValueAsString(Map.of("runId", narrowed.path("id").asText()))));
        assertThat(data(submit(preview, "IDENTITY_ADMIN", null)).path("status").asText()).isEqualTo("READY");
    }

    @Test
    void onlyRepeatedDisableSignalsAreAppliedAndThePreviewUsesTheLatestRead() throws Exception {
        String source = create("signals");
        db.update("""
                INSERT INTO organization_role_binding(id,organization_id,user_id,role,created_by)
                VALUES ('signals-members','signals','IDENTITY_ADMIN','MEMBER_ADMIN','IDENTITY_ADMIN')
                """);
        var carol = new Person("7e0ad16f-04b3-410c-b5ab-43e2417abbbb", "carol", "Carol", null, null, null, false);
        var groups = List.of(new Group("f2ac88b8-a686-4241-96ca-62f868fc8a61", "Team", List.of(BOB.id())));
        doReturn(new Snapshot(List.of(ALICE, BOB, carol), groups, 0, 0)).when(reader).read(any(), any());
        checkAndActivate(source, 2);
        String preview = source + "/preview";
        var first = data(submit(preview, "IDENTITY_ADMIN", null));
        var ids = changes(first).stream().map(Change::id).toList();
        data(submit(source + "/runs/" + first.path("id").asText() + "/apply", "IDENTITY_ADMIN",
                mapper.writeValueAsString(Map.of("selected", ids))));
        data(submit(source + "/schedule?version=4", "IDENTITY_ADMIN", "{\"autoSuspend\":true}"));
        var initial = new Snapshot(List.of(disabled(ALICE), disabled(BOB), carol), groups, 0, 0);
        var renamed = new Person(BOB.id(), BOB.login(), "Robert", BOB.email(), null, null, false);
        var reviewed = new Snapshot(List.of(disabled(ALICE), renamed, disabled(carol)), groups, 0, 0);
        doReturn(initial, reviewed).when(reader).read(any(), any());
        var result = data(submit(preview, "IDENTITY_ADMIN", null));
        assertThat(result.path("status").asText()).isEqualTo("READY");
        assertThat(result.path("autoSuspended").asInt()).isOne();
        var remaining = changes(result);
        assertThat(remaining).extracting(c -> c.action() + ":" + c.label())
                .containsExactlyInAnyOrder("UPDATE_USER:Robert", "SUSPEND:Carol");
        assertThat(db.queryForList("SELECT subject FROM ldap_sync_person WHERE organization_id='signals' AND source_suspended",
                String.class)).containsExactly(ALICE.id());
        var update = remaining.stream().filter(c -> "UPDATE_USER".equals(c.action())).findFirst().orElseThrow().id();
        data(submit(source + "/runs/" + result.path("id").asText() + "/apply", "IDENTITY_ADMIN",
                mapper.writeValueAsString(Map.of("selected", List.of(update)))));
        for (var reduced : List.of(new Snapshot(reviewed.people(), List.of(), 0, 0),
                new Snapshot(List.of(), groups, 0, 0))) {
            doReturn(reviewed, reduced).when(reader).read(any(), any());
            assertThat(data(submit(preview, "IDENTITY_ADMIN", null)).path("status").asText()).isEqualTo("SCOPE_CHANGED");
        }
        assertThat(db.queryForList("SELECT subject FROM ldap_sync_person WHERE organization_id='signals' AND source_suspended",
                String.class)).containsExactly(ALICE.id());
    }

    private List<Change> changes(JsonNode run) throws Exception {
        return List.of(mapper.treeToValue(run.path("changes"), Change[].class));
    }

    private static Person disabled(Person person) {
        return new Person(person.id(), person.login(), person.displayName(), person.email(), person.department(),
                person.employeeNumber(), true);
    }

    @Test
    void expiryDeletesPendingBatchesAndRetainsOnlyReplayDetailsForAppliedRows() throws Exception {
        String source = create("retention");
        db.update("""
                INSERT INTO login_connection(id,public_handle,organization_id,scope_type,display_name,adapter_key)
                VALUES ('login','ldap-staff','retention','ORGANIZATION','Employee login','ldap')
                """);
        var context = new Context("retention", source.substring(source.lastIndexOf('/') + 1), "login", "retention",
                "ldap_entry_uuid", 2);
        var expires = Instant.parse("2026-01-02T12:00:00Z");
        var rows = List.of(new BatchRow("member-b", "Bob", "READY"), new BatchRow("member-a", "Alice", "BOUND"));
        for (String id : List.of("applied", "pending")) {
            batches.save(context, "IDENTITY_ADMIN", new Batch(id, rows, expires, false), "digest");
        }
        batches.complete("applied", expires.minusSeconds(5));
        store.expire(expires.minusSeconds(1));
        assertThat(batches.load(context, "applied", "IDENTITY_ADMIN", false).batch().rows()).isEqualTo(rows);
        store.expire(expires);
        assertThat(db.queryForObject("SELECT count(*) FROM ldap_sync_batch WHERE id='pending'", Integer.class)).isZero();
        var replay = batches.load(context, "applied", "IDENTITY_ADMIN", false).batch();
        assertThat(replay.applied()).isTrue();
        assertThat(replay.rows()).containsExactly(new BatchRow("member-b", null, "READY"), new BatchRow("member-a", null, "BOUND"));
    }

    @Test
    void managesPermissionsPartialApplyReplayEmptyScopeAndLeaseTakeover() throws Exception {
        organization("sync-test");
        submit(BASE, "LOGIN_SECRET_ADMIN", CONFIG).andExpect(status().isForbidden());
        submit(BASE, "IDENTITY_ADMIN", CONFIG.replace("ou=people", "ou=other")).andExpect(status().isBadRequest());
        String source = BASE + "/" + data(submit(BASE, "IDENTITY_ADMIN", CONFIG)).path("id").asText();
        String secret = mapper.writeValueAsString(Map.of("password", "fixture-bind-value"));
        submit(source + "/secret?version=1", "IDENTITY_ADMIN", secret).andExpect(status().isForbidden());
        assertThat(data(submit(source + "/secret?version=1", "LOGIN_SECRET_ADMIN", secret)).toString())
                .doesNotContain("fixture-bind-value", "cn=reader");
        String check = source + "/check?version=2";
        String login = mapper.writeValueAsString(Map.of("loginName", "alice"));
        submit(check, "LOGIN_SECRET_ADMIN", login).andExpect(status().isForbidden());
        assertThat(data(submit(check, "IDENTITY_ADMIN", login)).path("verified").asBoolean()).isTrue();
        submit(check, "IDENTITY_ADMIN", login).andExpect(status().isConflict());
        data(submit(source + "/activate?version=3", "IDENTITY_ADMIN", null));
        submit(source + "/schedule?version=4", "IDENTITY_ADMIN", "{\"autoSuspend\":true}")
                .andExpect(status().isForbidden());
        String preview = source + "/preview";
        submit(preview, "ORG_AUDITOR", null).andExpect(status().isForbidden());
        var first = data(submit(preview, "IDENTITY_ADMIN", null));
        assertThat(first.path("changes").size()).isEqualTo(2);
        String apply = source + "/runs/" + first.path("id").asText() + "/apply";
        var chosen = mapper.writeValueAsString(Map.of("selected", List.of(first.at("/changes/0/id").asText())));
        assertThat(data(submit(apply, "IDENTITY_ADMIN", chosen)).path("appliedCount").asInt()).isEqualTo(1);
        assertThat(data(submit(apply, "IDENTITY_ADMIN", chosen)).path("status").asText()).isEqualTo("APPLIED");
        assertThat(data(submit(preview, "IDENTITY_ADMIN", null)).path("changes").size()).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM ldap_sync_person WHERE organization_id='sync-test'", Integer.class)).isOne();
        assertThat(db.queryForObject("SELECT count(*) FROM audit_log WHERE action='LDAP_DIRECTORY_APPLIED' AND organization_id='sync-test'", Integer.class)).isOne();
        assertThat(db.queryForObject("SELECT envelope::text FROM ldap_sync_source WHERE organization_id='sync-test'", String.class))
                .doesNotContain("fixture-bind-value");
        var auditor = mvc.perform(get(source + "/runs").with(authentication(auth("ORG_AUDITOR"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(auditor).doesNotContain("Alice", "Bob", "fixture-bind-value");
        doReturn(new Snapshot(List.of(), List.of(), 0, 0)).when(reader).read(any(), any());
        var empty = data(submit(preview, "IDENTITY_ADMIN", null));
        assertThat(empty.path("status").asText()).isEqualTo("SCOPE_CHANGED");
        assertThat(db.queryForObject("SELECT count(*) FROM ldap_sync_person WHERE organization_id='sync-test'", Integer.class)).isOne();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("not released");
            return PEOPLE;
        }).doReturn(PEOPLE).when(reader).read(any(), any());
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var late = workers.submit(() -> submit(preview, "IDENTITY_ADMIN", null).andReturn().getResponse().getStatus());
            try {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                submit(preview, "IDENTITY_ADMIN", null).andExpect(status().isConflict());
                var history = get(source + "/runs").with(authentication(auth("IDENTITY_ADMIN")));
                assertThat(data(mvc.perform(history)).at("/0/status").asText()).isEqualTo("RUNNING");
                db.update("UPDATE ldap_sync_source SET lease_until=now()-interval '1 second' WHERE organization_id='sync-test'");
                assertThat(data(mvc.perform(history)).at("/0/status").asText()).isEqualTo("STALE");
                runs.scheduled();
                assertThat(db.queryForObject("SELECT status FROM ldap_sync_run WHERE organization_id='sync-test' ORDER BY generation DESC LIMIT 1",
                        String.class)).isEqualTo("STALE");
                db.update("UPDATE ldap_sync_source SET next_run=now(),interval_minutes=15 WHERE organization_id='sync-test'");
                runs.scheduled();
            } finally {
                release.countDown();
            }
            assertThat(late.get(10, TimeUnit.SECONDS)).isEqualTo(409);
        }
        assertThat(db.queryForObject("SELECT status FROM ldap_sync_run WHERE trigger_kind='SCHEDULED'", String.class))
                .isEqualTo("READY");
        data(submit(source + "/suspend?version=4", "IDENTITY_ADMIN", null));
        assertThat(db.queryForObject("SELECT status FROM ldap_sync_run WHERE trigger_kind='SCHEDULED'", String.class))
                .isEqualTo("STALE");
    }

    private ResultActions submit(String path, String actor, String body) throws Exception {
        var request = post(path).with(authentication(auth(actor))).with(csrf());
        return mvc.perform(body == null ? request : request.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private JsonNode data(ResultActions result) throws Exception {
        return mapper.readTree(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).path("data");
    }

    private UsernamePasswordAuthenticationToken auth(String actor) {
        return new UsernamePasswordAuthenticationToken(
                new PlatformPrincipal(actor, actor, null, "", "local", Set.of()), null, List.of());
    }
}
