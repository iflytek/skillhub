package com.iflytek.skillhub.service.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.config.DirectoryPullProperties;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol;
import com.iflytek.skillhub.config.FeishuDirectoryProperties;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.organization.DirectoryReconciliationRepository;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationRole;
import com.iflytek.skillhub.domain.organization.OrganizationRoleBinding;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.service.directory.FeishuDirectoryClient.Failure;
import com.iflytek.skillhub.service.directory.FeishuDirectoryClient.Member;
import com.iflytek.skillhub.service.directory.FeishuDirectoryClient.Snapshot;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {
        "skillhub.builtin-skills.enabled=false",
        "skillhub.bootstrap.admin.enabled=false",
        "skillhub.identity.feishu-directory.enabled=true",
        "skillhub.identity.directory-pull.scheduling-enabled=true",
        "skillhub.identity.feishu-directory.app-id=cli_fixture",
        "skillhub.identity.feishu-directory.app-secret=fixture-secret"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
@Testcontainers
class FeishuDirectoryReconciliationIntegrationTest {
    private static final String APP_ID = "cli_fixture";
    private static final String SECRET = "fixture-secret";
    private static final String GROUP = "g_fixture";
    private static final String CREATE = "{\"groupId\":\"g_fixture\"}";
    private static final Member ALICE = new Member("ou_alice", "Test Alice");
    private static final Member BOB = new Member("ou_bob", "Test Bob");

    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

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

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entities;
    @Autowired TransactionTemplate transaction;
    @Autowired FeishuDirectoryProperties properties;
    @Autowired FeishuDirectoryReconciliationService reconciliation;
    @Autowired DirectoryReconciliationRepository repository;
    @Autowired DirectoryPullProperties pull;
    @MockitoBean WorkplaceSnapshotReader workplace;
    @MockitoBean DirectoryPreviewScheduler scheduler;
    @MockitoBean FeishuDirectoryClient provider;
    @MockitoBean ObjectStorageService storage;
    @MockitoBean SearchRebuildService searchRebuild;

    @Test
    void previewsAppliesAndRemovesOnlyItsOwnGroupEdge() throws Exception {
        Fixture fixture = fixture();
        String base = fixture.base();
        doReturn(snapshot("scope-a", "Original", ALICE, BOB)).when(provider).read(APP_ID, SECRET, GROUP);

        submit(base, fixture.owner(), CREATE).andExpect(status().isForbidden());
        var created = data(submit(base, fixture.admin(), CREATE));
        assertThat(created.path("status").asText()).isEqualTo("DRAFT");
        assertThat(created.toString()).doesNotContain(SECRET, APP_ID);
        String id = created.path("id").asText();
        String connection = base + "/" + id;
        submit(base, fixture.admin(), CREATE).andExpect(status().isConflict());

        data(submit(connection + "/test", fixture.admin(), null));
        data(submit(connection + "/activate", fixture.admin(), null));
        mvc.perform(get("/api/v1/organizations/" + fixture.organization() + "/directory-connections")
                        .with(authentication(auth(fixture.admin()))))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data").isEmpty());
        mvc.perform(get("/api/v1/organizations/" + fixture.organization() + "/directory-connections/" + id
                        + "/scim/v2/Users").header("Authorization", "Bearer fixture-token"))
                .andExpect(status().isUnauthorized());

        var first = preview(connection, fixture);
        assertThat(first.path("status").asText()).isEqualTo("READY");
        assertThat(first.path("changes").size()).isEqualTo(5);
        assertThat(count("directory_group", id)).isZero();
        String firstRun = run(connection, first);
        submit(firstRun, fixture.owner(), null).andExpect(status().isForbidden());
        assertThat(data(submit(firstRun, fixture.admin(), null)).path("status").asText()).isEqualTo("APPLIED");
        data(submit(firstRun, fixture.admin(), null));
        String group = jdbc.queryForObject("SELECT id FROM directory_group WHERE directory_connection_id = ?",
                String.class, id);
        assertThat(count("directory_group_member", id)).isEqualTo(2L);
        assertThat(preview(connection, fixture).path("status").asText()).isEqualTo("NO_CHANGES");

        doReturn(snapshot("scope-a", "Renamed", ALICE)).when(provider).read(APP_ID, SECRET, GROUP);
        var next = preview(connection, fixture);
        assertThat(next.path("changes").size()).isEqualTo(2);
        assertThat(count("directory_group_member", id)).isEqualTo(2L);
        data(submit(run(connection, next), fixture.admin(), null));
        assertThat(count("directory_group_member", id)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT display_name FROM directory_group WHERE id = ?", String.class, group))
                .isEqualTo("Renamed");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM organization_membership WHERE organization_id = ? AND status = 'PROVISIONED'
                """, Long.class, fixture.organization())).isEqualTo(2L);
        assertThat(jdbc.queryForObject("SELECT status FROM organization_membership WHERE id = ?",
                String.class, fixture.manualId())).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_log WHERE organization_id = ? AND action = 'FEISHU_DIRECTORY_APPLIED'
                """, Long.class, fixture.organization())).isEqualTo(2L);

        mvc.perform(get(connection + "/runs").with(authentication(auth(fixture.owner()))))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].status")
                        .value("APPLIED"));
    }

    @Test
    void failsClosedOnScopeChangeIncompleteReadAndStalePreview() throws Exception {
        Fixture fixture = fixture();
        doThrow(new Failure("SCOPE")).when(provider).read(APP_ID, SECRET, GROUP);
        submit(fixture.base(), fixture.admin(), CREATE).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM directory_connection WHERE organization_id = ?
                """, Long.class, fixture.organization())).isZero();
        doReturn(snapshot("scope-a", "Original", ALICE, BOB)).when(provider).read(APP_ID, SECRET, GROUP);
        String id = data(submit(fixture.base(), fixture.admin(), CREATE)).path("id").asText();
        String connection = fixture.base() + "/" + id;
        doThrow(new Failure("SCOPE")).when(provider).read(APP_ID, SECRET, GROUP);
        submit(connection + "/test", fixture.admin(), null).andExpect(status().isBadRequest());
        submit(connection + "/activate", fixture.admin(), null).andExpect(status().isBadRequest());
        doReturn(snapshot("scope-a", "Original", ALICE, BOB)).when(provider).read(APP_ID, SECRET, GROUP);
        data(submit(connection + "/activate", fixture.admin(), null));
        data(submit(run(connection, preview(connection, fixture)), fixture.admin(), null));

        doThrow(new Failure("INCOMPLETE")).when(provider).read(APP_ID, SECRET, GROUP);
        JsonNode failed = preview(connection, fixture);
        assertThat(failed.path("errorCode").asText()).isEqualTo("INCOMPLETE");
        assertThat(failed.path("status").asText()).isEqualTo("FAILED");
        submit(run(connection, failed), fixture.admin(), null).andExpect(status().isConflict());
        assertThat(count("directory_group_member", id)).isEqualTo(2L);

        doReturn(snapshot("scope-a", "Original", ALICE)).when(provider).read(APP_ID, SECRET, GROUP);
        var removal = preview(connection, fixture);
        doReturn(snapshot("scope-b", "Original", ALICE)).when(provider).read(APP_ID, SECRET, GROUP);
        submit(run(connection, removal), fixture.admin(), null).andExpect(status().isConflict());
        assertThat(count("directory_group_member", id)).isEqualTo(2L);
        assertThat(preview(connection, fixture).path("errorCode").asText()).isEqualTo("SCOPE_CHANGED");

        doReturn(snapshot("scope-a", "Original", ALICE)).when(provider).read(APP_ID, SECRET, GROUP);
        data(submit(connection + "/suspend", fixture.admin(), null));
        submit(connection + "/preview", fixture.admin(), null).andExpect(status().isConflict());
        data(submit(connection + "/activate", fixture.admin(), null));
        submit(run(connection, removal), fixture.admin(), null).andExpect(status().isConflict());
        var expired = preview(connection, fixture);
        jdbc.update("""
                UPDATE directory_reconciliation_run
                SET created_at = created_at - interval '16 minutes' WHERE id = ?
                """, expired.path("id").asText());
        submit(run(connection, expired), fixture.admin(), null).andExpect(status().isConflict());
        assertThat(count("directory_group_member", id)).isEqualTo(2L);
    }

    @Test
    void onlyOneCompetingPreviewCanBeAppliedAndOtherOrganizationsCannotAccessIt() throws Exception {
        Fixture other = fixture();
        Fixture fixture = fixture();
        doReturn(snapshot("scope-a", "Original", ALICE)).when(provider).read(APP_ID, SECRET, GROUP);
        String id = data(submit(fixture.base(), fixture.admin(), CREATE)).path("id").asText();
        String connection = fixture.base() + "/" + id;
        data(submit(connection + "/activate", fixture.admin(), null));
        String first = run(connection, preview(connection, fixture));
        String second = run(connection, preview(connection, fixture));

        submit(first, other.admin(), null).andExpect(status().isForbidden());
        mvc.perform(get(other.base() + "/" + id + "/runs").with(authentication(auth(other.admin()))))
                .andExpect(status().isNotFound());
        mvc.perform(post(first).with(authentication(auth(fixture.admin())))).andExpect(status().isUnauthorized());
        assertThat(count("directory_group_member", id)).isZero();

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var applyFirst = executor.submit(() -> submit(first, fixture.admin(), null)
                    .andReturn().getResponse().getStatus());
            var applySecond = executor.submit(() -> submit(second, fixture.admin(), null)
                    .andReturn().getResponse().getStatus());
            assertThat(List.of(applyFirst.get(15, TimeUnit.SECONDS), applySecond.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(count("directory_group_member", id)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_log WHERE organization_id = ? AND action = 'FEISHU_DIRECTORY_APPLIED'
                """, Long.class, fixture.organization())).isEqualTo(1L);
    }

    @Test
    void scheduledWorkersPublishOnceAndNeverApplyEvenWhenTheEntireGroupLeaves() throws Exception {
        Fixture fixture = fixture();
        doReturn(snapshot("scope-a", "Original", ALICE, BOB)).when(provider).read(APP_ID, SECRET, GROUP);
        String id = data(submit(fixture.base(), fixture.admin(), CREATE)).path("id").asText();
        var scope = new Scope(fixture.organization(), id);
        String connection = fixture.base() + "/" + id;
        data(submit(connection + "/activate", fixture.admin(), null));
        String schedule = connection + "/schedule";
        submit(schedule, fixture.owner(), "{\"minutes\":15}").andExpect(status().isForbidden());
        submit(schedule, fixture.admin(), "{\"minutes\":1}").andExpect(status().isBadRequest());
        data(submit(schedule, fixture.admin(), "{\"minutes\":30}"));
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = workers.submit(() -> reconciliation.scheduledPreview(scope));
            var two = workers.submit(() -> reconciliation.scheduledPreview(scope));
            one.get(10, TimeUnit.SECONDS);
            two.get(10, TimeUnit.SECONDS);
        }
        assertThat(count("directory_group", id)).isZero();
        assertThat(count("directory_group_member", id)).isZero();
        var history = reconciliation.history(scope, fixture.owner());
        assertThat(history).singleElement().satisfies(run -> assertThat(run.scheduled()).isTrue());
        assertThat(repository.find(scope).orElseThrow().alert()).isEqualTo("REVIEW");
        reconciliation.apply(scope, fixture.admin(), history.getFirst().id(), null);
        assertThat(repository.find(scope).orElseThrow().lastAppliedAt()).isNotNull();

        doReturn(snapshot("scope-a", "Original", ALICE)).when(provider).read(APP_ID, SECRET, GROUP);
        var removal = preview(connection, fixture);
        doReturn(snapshot("scope-a", "Renamed", ALICE)).when(provider).read(APP_ID, SECRET, GROUP);
        submit(run(connection, removal), fixture.admin(), null).andExpect(status().isConflict());
        var stale = repository.find(scope).orElseThrow();
        assertThat(stale.alert()).isEqualTo("STALE_PREVIEW");
        assertThat(stale.nextAt()).isNotNull();
        assertThat(stale.retryable()).isTrue();
        jdbc.update("UPDATE directory_reconciliation_source SET next_at=now() WHERE directory_connection_id=?", id);
        reconciliation.scheduledPreview(scope);
        assertThat(repository.find(scope).orElseThrow().alert()).isEqualTo("REVIEW");
        assertThat(count("directory_group_member", id)).isEqualTo(2);

        doThrow(DirectoryReadFailure.temporary(429, "300")).when(provider).read(APP_ID, SECRET, GROUP);
        var before = Instant.now();
        preview(connection, fixture);
        var delayed = repository.find(scope).orElseThrow();
        assertThat(delayed.nextAt()).isAfterOrEqualTo(before.plusSeconds(299));
        assertThat(delayed.retryable()).isTrue();
        for (int i = 0; i < 3; i++) {
            jdbc.update("UPDATE directory_reconciliation_source SET next_at=now() WHERE directory_connection_id=?", id);
            reconciliation.scheduledPreview(scope);
        }
        var exhausted = repository.find(scope).orElseThrow();
        assertThat(exhausted.nextAt()).isNull();
        assertThat(exhausted.alertSince()).isEqualTo(delayed.alertSince());
        assertThat(exhausted.failures()).isEqualTo(4);
        doThrow(new Failure("SCOPE")).when(provider).read(APP_ID, SECRET, GROUP);
        preview(connection, fixture);
        assertThat(repository.find(scope).orElseThrow().retryable()).isFalse();
        assertThat(repository.find(scope).orElseThrow().nextAt()).isNull();

        doReturn(snapshot("scope-a", "Original")).when(provider).read(APP_ID, SECRET, GROUP);
        var empty = preview(connection, fixture);
        assertThat(empty.path("requiresRemovalReview").asBoolean()).isTrue();
        assertThat(empty.path("originalMembers").asInt()).isEqualTo(2);
        assertThat(repository.find(scope).orElseThrow().failures()).isZero();
        String apply = run(connection, empty);
        submit(apply, fixture.admin(), null).andExpect(status().isConflict());
        submit(apply, fixture.admin(), "{\"groupId\":\"other\",\"originalMembers\":2,\"removedRelationships\":2}")
                .andExpect(status().isConflict());
        assertThat(count("directory_group_member", id)).isEqualTo(2);
        data(submit(apply, fixture.admin(), "{\"groupId\":\"g_fixture\",\"originalMembers\":2,\"removedRelationships\":2}"));
        assertThat(count("directory_group_member", id)).isZero();
        assertThat(repository.find(scope).orElseThrow().alert()).isNull();
        assertThat(preview(connection, fixture).path("status").asText()).isEqualTo("NO_CHANGES");
        data(submit(schedule, fixture.admin(), "{}"));
        assertThat(repository.find(scope).orElseThrow().nextAt()).isNull();
    }

    @Test
    void multiDepartmentProfilesRemainIsolatedAndChangedRevisionsInvalidatePendingApproval() throws Exception {
        var other = fixture();
        var fixture = fixture();
        var ding = profile(fixture, DirectoryConnectionProtocol.DINGTALK, 1);
        var wecom = profile(fixture, DirectoryConnectionProtocol.WECOM, 1);
        pull.setProfiles(java.util.Map.of("ding", ding, "wecom", wecom));
        try {
            submit(other.base() + "/profiles/ding", other.admin(), null).andExpect(status().isConflict());
            var original = departments(true);
            doReturn(original).when(workplace).read(ding);
            doReturn(original).when(workplace).read(wecom);
            var dingId = data(submit(fixture.base() + "/profiles/ding", fixture.admin(), null)).path("id").asText();
            var wecomId = data(submit(fixture.base() + "/profiles/wecom", fixture.admin(), null)).path("id").asText();
            for (String id : List.of(dingId, wecomId)) {
                String connection = fixture.base() + "/" + id;
                var tested = data(submit(connection + "/activate", fixture.admin(), null));
                assertThat(tested.path("memberCount").asInt()).isEqualTo(2);
                var candidate = preview(connection, fixture);
                assertThat(count("directory_group", id)).isZero();
                data(submit(run(connection, candidate), fixture.admin(), null));
                assertThat(count("directory_group", id)).isEqualTo(2);
                assertThat(count("directory_group_member", id)).isEqualTo(3);
            }
            assertThat(jdbc.queryForObject("SELECT count(*) FROM organization_membership WHERE organization_id=? AND source_type='DIRECTORY'",
                    Integer.class, fixture.organization())).isEqualTo(4);
            String connection = fixture.base() + "/" + dingId;
            doReturn(departments(false)).when(workplace).read(ding);
            var pending = preview(connection, fixture);
            var updated = profile(fixture, DirectoryConnectionProtocol.DINGTALK, 2);
            pull.setProfiles(java.util.Map.of("ding", updated, "wecom", wecom));
            submit(run(connection, pending), fixture.admin(), null).andExpect(status().isConflict());
            assertThat(count("directory_group_member", dingId)).isEqualTo(3);
            doReturn(departments(false)).when(workplace).read(updated);
            var renewed = preview(connection, fixture);
            assertThat(renewed.path("removedRelationships").asInt()).isEqualTo(1);
            data(submit(run(connection, renewed), fixture.admin(), null));
            assertThat(count("directory_group_member", dingId)).isEqualTo(2);
            assertThat(count("directory_group_member", wecomId)).isEqualTo(3);
            assertThat(preview(connection, fixture).path("status").asText()).isEqualTo("NO_CHANGES");
        } finally {
            pull.setProfiles(java.util.Map.of());
        }
    }

    private DirectoryPullProperties.Profile profile(Fixture fixture, DirectoryConnectionProtocol protocol, int revision) {
        return new DirectoryPullProperties.Profile(true, fixture.organization(), protocol, List.of("2", "3"),
                "local-profile", "test-app", "42", null, null, null, revision);
    }

    private DirectorySnapshot departments(boolean shared) {
        var builder = new DirectorySnapshot.Builder();
        builder.group("2", "Teams");
        builder.group("3", "Teams");
        builder.member("2", "a", "Lee");
        if (shared) {
            builder.member("3", "a", "Lee");
        }
        builder.member("3", "b", "Lee");
        return builder.complete(List.of("2", "3"), "profile-scope");
    }

    private long count(String table, String id) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE directory_connection_id = ?",
                Long.class, id);
    }

    private Snapshot snapshot(String scope, String name, Member... members) {
        return new Snapshot(name, scope, List.of(members));
    }

    private String run(String connection, JsonNode preview) {
        return connection + "/runs/" + preview.path("id").asText() + "/apply";
    }

    private JsonNode preview(String connection, Fixture fixture) throws Exception {
        return data(submit(connection + "/preview", fixture.admin(), null));
    }

    private ResultActions submit(String path, String actor, String json) throws Exception {
        var request = post(path).with(authentication(auth(actor))).with(csrf());
        return mvc.perform(json == null ? request : request.contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private JsonNode data(ResultActions result) throws Exception {
        return mapper.readTree(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray())
                .path("data");
    }

    private UsernamePasswordAuthenticationToken auth(String actor) {
        return new UsernamePasswordAuthenticationToken(
                new PlatformPrincipal(actor, actor, null, "", "local", Set.of()), null, List.of());
    }

    private Fixture fixture() {
        Fixture fixture = transaction.execute(ignored -> {
            String owner = "owner-" + UUID.randomUUID();
            String admin = "admin-" + UUID.randomUUID();
            entities.persist(new UserAccount(owner, owner, owner + "@example.test", ""));
            entities.persist(new UserAccount(admin, admin, admin + "@example.test", ""));
            entities.flush();
            Instant now = Instant.now();
            Organization organization = Organization.create("pilot-" + UUID.randomUUID(), "Feishu pilot", owner, now);
            entities.persist(organization);
            entities.flush();
            var manual = OrganizationMembership.provisioned(organization.getId(), MembershipSourceType.MANUAL,
                    "manual-" + owner, owner, owner + "@example.test", now);
            manual.activate(owner, now);
            entities.persist(manual);
            var identity = OrganizationMembership.provisioned(organization.getId(), MembershipSourceType.MANUAL,
                    "manual-" + admin, admin, admin + "@example.test", now);
            identity.activate(admin, now);
            entities.persist(identity);
            entities.flush();
            entities.persist(OrganizationRoleBinding.grant(
                    organization.getId(), owner, OrganizationRole.ORG_OWNER, owner, now));
            entities.persist(OrganizationRoleBinding.grant(
                    organization.getId(), admin, OrganizationRole.IDENTITY_ADMIN, owner, now));
            return new Fixture(organization.getId(), owner, admin, manual.getId());
        });
        properties.setOrganizationId(fixture.organization());
        return fixture;
    }

    private record Fixture(String organization, String owner, String admin, String manualId) {
        String base() {
            return "/api/v1/organizations/" + organization + "/directory-reconciliation";
        }
    }
}
