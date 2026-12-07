package com.iflytek.skillhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.service.NamespaceEnrollmentBackfillService;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {
    "skillhub.namespace.enrollment.enabled=true",
    "skillhub.scheduling.enabled=false",
    "skillhub.builtin-skills.enabled=false",
    "skillhub.bootstrap.admin.enabled=false"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
@Testcontainers
class NamespaceEnrollmentManagementIntegrationTest {
    private static final String ADMIN = "/api/v1/admin/namespace-enrollment";
    private static final String ISSUER = "https://enrollment-fixture.example.test";
    private static final String ORGANIZATION = "ORGANIZATION";
    private static final String ALL_ACCOUNTS = "ALL_ACCOUNTS";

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

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired NamespaceEnrollmentBackfillService backfill;
    @Autowired PlatformTransactionManager transactions;
    @MockBean ObjectStorageService storage;
    @MockBean SearchRebuildService searchRebuild;

    @Test
    void managementRequiresCurrentOrganizationAndTeamOwnershipAndDisallowsCrossTenantIds() throws Exception {
        String owner = user("owner");
        String teamOnly = user("team-only");
        String orgOnly = user("org-only");
        String org = organization(owner);
        String otherOrg = organization(owner);
        allowOrg(org, teamOnly, "IDENTITY_ADMIN");
        allowOrg(org, orgOnly, "ORG_OWNER");
        long target = team(owner);
        member(target, teamOnly, "OWNER");
        member(target, orgOnly, "ADMIN");
        var request = policy(ORGANIZATION, target);
        mvc.perform(get(orgBase(org) + "/policies")).andExpect(status().isUnauthorized());
        postAs(orgBase(org) + "/policies", teamOnly, false, request).andExpect(status().isForbidden());
        postAs(orgBase(org) + "/policies", orgOnly, false, request).andExpect(status().isForbidden());
        getAs(orgBase(org) + "/targets", orgOnly, false).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        postAs(orgBase(org) + "/policies", owner, false,
                Map.of("audience", ORGANIZATION, "targetNamespaceIds", List.of(target), "role", "ADMIN"))
                .andExpect(status().isBadRequest());
        postAs(ADMIN + "/policies", owner, false, policy(ALL_ACCOUNTS, target)).andExpect(status().isForbidden());
        postAs(ADMIN + "/policies", owner, true, policy(ALL_ACCOUNTS, target)).andExpect(status().isForbidden());
        JsonNode draft = data(postAs(orgBase(org) + "/policies", owner, false, request));
        String path = "/policies/" + draft.get("id").asLong();
        assertThat(draft.get("organizationId").asText()).isEqualTo(org);
        getAs(orgBase(otherOrg) + path, owner, false).andExpect(status().isNotFound());
        var active = data(postAs(orgBase(org) + path + "/enable", owner, false, Map.of("version", 1)));
        data(postAs(orgBase(org) + path + "/pause", owner, false, Map.of("version", version(active))));
        postAs(orgBase(org) + "/policies", owner, false, request).andExpect(status().isConflict());
    }

    @Test
    void organizationPreviewUsesCurrentScopedBindingAndNeverWritesGrants() throws Exception {
        String owner = user("org-owner");
        String org = organization(owner);
        String otherOrg = organization(owner);
        String eligible = user("bound");
        String unbound = user("unbound");
        String mismatched = user("mismatched");
        String outsider = user("outsider");
        String existing = user("existing");
        for (String user : List.of(eligible, unbound, mismatched, existing)) {
            organizationMember(org, user);
        }
        organizationMember(otherOrg, outsider);
        String connection = connection(org, owner);
        String foreignConnection = connection(otherOrg, owner);
        bind(org, connection, eligible);
        bind(org, connection, existing);
        bind(otherOrg, foreignConnection, mismatched);
        bind(otherOrg, foreignConnection, outsider);
        long target = team(owner);
        member(target, existing, "ADMIN");
        var active = createActive(orgBase(org), owner, false, ORGANIZATION, target);
        String path = orgBase(org) + "/policies/" + active.get("id").asLong();
        var preview = data(postAs(path + "/backfill/previews", owner, false, Map.of("version", version(active),
                "selection", "SELECTED", "userIds", List.of(eligible, unbound, mismatched, outsider, existing))));
        assertThat(preview.get("total").asInt()).isEqualTo(4);
        assertThat(item(preview, eligible).get("status").asText()).isEqualTo("PENDING");
        assertThat(item(preview, unbound).get("reason").asText()).isEqualTo("IDENTITY_INELIGIBLE");
        assertThat(item(preview, mismatched).get("reason").asText()).isEqualTo("IDENTITY_INELIGIBLE");
        assertThat(item(preview, existing).get("status").asText()).isEqualTo("EXISTING_ACCESS");
        assertThat(grants(target)).isZero();
        var run = data(postAs(path + "/backfill/previews/" + preview.get("id").asText() + "/confirm", owner, false,
                Map.of("confirmed", true)));
        var result = drain(path, owner, false, run.get("id").asText());
        assertThat(item(result, eligible).get("status").asText()).isEqualTo("GRANTED");
        assertThat(grants(target)).isEqualTo(1);
        var runs = data(getAs(path + "/backfill/runs?size=1", owner, false));
        assertThat(runs.get("total").asLong()).isEqualTo(1);
        assertThat(runs.get("items").get(0).get("id").asText()).isEqualTo(run.get("id").asText());
        var scopedGrants = data(getAs(path + "/grants?userId=" + eligible + "&namespaceId=" + target, owner, false));
        assertThat(scopedGrants.get("total").asLong()).isEqualTo(1);
        assertThat(scopedGrants.get("items").get(0).get("userId").asText()).isEqualTo(eligible);
        var audit = data(getAs(path + "/audit?userId=" + eligible + "&namespaceId=" + target
                + "&revision=" + version(active) + "&result=SUCCESS&size=1", owner, false));
        assertThat(audit.get("total").asLong()).isEqualTo(1);
        assertThat(audit.get("items").get(0).get("action").asText()).isEqualTo("NAMESPACE_ENROLLMENT_GRANTED");
        assertThat(audit.get("items").get(0).get("result").asText()).isEqualTo("SUCCESS");
    }

    @Test
    void deploymentEnterpriseBackfillUsesTheExactCurrentMembershipLifecycle() throws Exception {
        String admin = superAdmin();
        String org = organization(admin);
        String employee = user("current-employee");
        String former = user("former-employee");
        organizationMember(org, employee);
        String connection = connection(org, admin);
        bind(org, connection, employee);
        bind(org, connection, former);
        long target = team(admin);
        var policy = data(postAs(ADMIN + "/policies", admin, true, Map.of("audience", "EXTERNAL_SOURCES",
                "targetNamespaceIds", List.of(target), "sourceIds", List.of("enterprise:" + connection))));
        String path = ADMIN + "/policies/" + policy.get("id").asLong();
        var active = data(postAs(path + "/enable", admin, true, Map.of("version", version(policy))));
        String run = selectAndConfirm(path, admin, active, employee, former);
        var result = drain(path, admin, true, run);
        assertThat(item(result, employee).get("status").asText()).isEqualTo("GRANTED");
        assertThat(item(result, former).get("reason").asText()).isEqualTo("IDENTITY_INELIGIBLE");
        String membership = jdbc.queryForObject("""
                SELECT id FROM organization_membership WHERE organization_id = ? AND user_id = ?
                """, String.class, org, employee);
        assertThat(jdbc.queryForObject("""
                SELECT organization_member_id FROM namespace_enrollment_grant WHERE namespace_id = ? AND user_id = ?
                """, String.class, target, employee)).isEqualTo(membership);
        var filtered = data(getAs(path + "/audit?userId=" + employee + "&namespaceId=" + target
                + "&sourceKey=enterprise:" + connection + "&action=NAMESPACE_ENROLLMENT_GRANTED"
                + "&revision=" + version(active) + "&result=SUCCESS&size=1", admin, true));
        assertThat(filtered.get("total").asLong()).isEqualTo(1);
        assertThat(filtered.get("items").get(0).get("actorId").asText()).isEqualTo(admin);
        assertThat(filtered.get("items").get(0).get("result").asText()).isEqualTo("SUCCESS");
        var wrongRevision = data(getAs(path + "/audit?action=NAMESPACE_ENROLLMENT_GRANTED&revision="
                + version(policy) + "&result=SUCCESS", admin, true));
        assertThat(wrongRevision.get("total").asLong()).isZero();
        var wrongResult = data(getAs(path + "/audit?action=NAMESPACE_ENROLLMENT_GRANTED&revision="
                + version(active) + "&result=DENIED", admin, true));
        assertThat(wrongResult.get("total").asLong()).isZero();
        getAs(path + "/audit?result=UNKNOWN", admin, true).andExpect(status().isBadRequest());
        var unrelated = data(getAs(path + "/audit?userId=" + former + "&action=NAMESPACE_ENROLLMENT_GRANTED", admin, true));
        assertThat(unrelated.get("total").asLong()).isZero();
        var created = data(getAs(path + "/audit?namespaceId=" + target + "&sourceKey=enterprise:" + connection
                + "&action=NAMESPACE_ENROLLMENT_POLICY_CREATED", admin, true));
        assertThat(created.get("total").asLong()).isEqualTo(1);
        jdbc.update("UPDATE organization_membership SET status = 'SUSPENDED' WHERE id = ?", membership);
        assertThat(liveGrants(target, employee)).isZero();
        jdbc.update("UPDATE organization_membership SET status = 'ACTIVE' WHERE id = ?", membership);
        assertThat(liveGrants(target, employee)).isEqualTo(1);
    }

    @Test
    void explicitFullSnapshotCannotExpandAndRevokedAccountsRequireIndividualApproval() throws Exception {
        String admin = superAdmin();
        String candidate = user("candidate");
        String existing = user("existing-manual");
        String excluded = user("reserved");
        jdbc.update("UPDATE user_account SET system_account = true WHERE id = ?", excluded);
        long target = team(admin);
        member(target, existing, "OWNER");
        postAs(ADMIN + "/policies", admin, true, Map.of("audience", ALL_ACCOUNTS, "targetNamespaceIds", List.of(target)))
                .andExpect(status().isBadRequest());
        postAs(ADMIN + "/policies", admin, true, Map.of("audience", "EXTERNAL_SOURCES", "targetNamespaceIds", List.of(target),
                "sourceIds", List.of("public:unconfigured-fixture"))).andExpect(status().isBadRequest());
        var active = createActive(ADMIN, admin, true, ALL_ACCOUNTS, target);
        String path = ADMIN + "/policies/" + active.get("id").asLong();
        var impact = data(postAs(path + "/impact-preview", admin, true, Map.of("version", version(active), "action", "ARCHIVE")));
        assertThat(impact.get("affectedGrants").asInt()).isZero();
        var preview = data(postAs(path + "/backfill/previews", admin, true, Map.of("version", version(active), "selection", "ALL")));
        assertThat(grants(target)).isZero();
        String late = user("late");
        String confirm = path + "/backfill/previews/" + preview.get("id").asText() + "/confirm";
        String run = data(postAs(confirm, admin, true, Map.of("confirmed", true))).get("id").asText();
        assertThat(data(postAs(confirm, admin, true, Map.of("confirmed", true))).get("id").asText()).isEqualTo(run);
        drain(path, admin, true, run);
        assertThat(liveGrants(target, late)).isZero();
        assertThat(liveGrants(target, excluded)).isZero();
        assertThat(liveGrants(target, existing)).isZero();
        assertThat(liveGrants(target, candidate)).isEqualTo(1);
        postAs(path + "/impact-confirm", admin, true,
                Map.of("previewId", impact.get("previewId").asText(), "version", version(active), "confirmed", true))
                .andExpect(status().isConflict());
        long grantId = jdbc.queryForObject("""
                SELECT id FROM namespace_enrollment_grant WHERE namespace_id = ? AND user_id = ? AND terminated_at IS NULL
                """, Long.class, target, candidate);
        data(postAs(path + "/grants/" + grantId + "/revoke", admin, true, Map.of("version", version(active))));
        var allAgain = data(postAs(path + "/backfill/previews", admin, true, Map.of("version", version(active), "selection", "ALL")));
        postAs(path + "/backfill/previews/" + allAgain.get("id").asText() + "/confirm", admin, true,
                Map.of("confirmed", true, "reapprovedUserIds", List.of(candidate))).andExpect(status().isBadRequest());
        var selected = data(postAs(path + "/backfill/previews", admin, true,
                Map.of("version", version(active), "selection", "SELECTED", "userIds", List.of(candidate))));
        assertThat(item(selected, candidate).get("status").asText()).isEqualTo("REAPPROVAL_REQUIRED");
        String selectedRun = data(postAs(path + "/backfill/previews/" + selected.get("id").asText() + "/confirm", admin, true,
                Map.of("confirmed", true, "reapprovedUserIds", List.of(candidate)))).get("id").asText();
        drain(path, admin, true, selectedRun);
        assertThat(liveGrants(target, candidate)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM namespace_enrollment_grant WHERE namespace_id = ? AND user_id = ? AND terminated_at IS NOT NULL
                """, Long.class, target, candidate)).isEqualTo(1);
        var refreshed = data(postAs(path + "/impact-preview", admin, true,
                Map.of("version", version(active), "action", "ARCHIVE")));
        data(postAs(path + "/impact-confirm", admin, true,
                Map.of("previewId", refreshed.get("previewId").asText(), "version", version(active), "confirmed", true)));
        assertThat(liveGrants(target, candidate)).isZero();
        assertThat(jdbc.queryForObject("SELECT role FROM namespace_member WHERE namespace_id = ? AND user_id = ?",
                String.class, target, existing)).isEqualTo("OWNER");
    }

    @Test
    void lockFailureRecoversOnlyFailedOriginalItemsAndActorAuthorityIsRechecked() throws Exception {
        String admin = superAdmin();
        String locked = user("locked");
        String available = user("available");
        long target = team(admin);
        var active = createActive(ADMIN, admin, true, ALL_ACCOUNTS, target);
        String path = ADMIN + "/policies/" + active.get("id").asLong();
        String run = selectAndConfirm(path, admin, active, locked, available);
        var acquired = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var locker = Executors.newVirtualThreadPerTaskExecutor()) {
            var lock = locker.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(ignored -> {
                jdbc.queryForObject("SELECT id FROM user_account WHERE id = ? FOR UPDATE", String.class, locked);
                acquired.countDown();
                await(release);
            }));
            try {
                await(acquired);
                var result = drain(path, admin, true, run);
                assertThat(item(result, locked).get("status").asText()).isEqualTo("FAILED");
                assertThat(item(result, available).get("status").asText()).isEqualTo("GRANTED");
                assertThat(result.get("retryable").asBoolean()).isTrue();
                var history = data(getAs(path + "/backfill/runs?size=1", admin, true)).get("items").get(0);
                assertThat(history.get("id").asText()).isEqualTo(run);
                assertThat(history.get("failedItems").asLong()).isEqualTo(1);
                assertThat(history.get("retryable").asBoolean()).isTrue();
            } finally {
                release.countDown();
            }
            lock.get(5, TimeUnit.SECONDS);
        }
        String late = user("late-retry");
        jdbc.update("""
                UPDATE namespace_enrollment_backfill_item SET attempts = 3 WHERE user_id = ? AND status = 'FAILED'
                  AND preview_id = (SELECT preview_id FROM namespace_enrollment_backfill_run WHERE id = ?)
                """, locked, Long.parseLong(run));
        data(postAs(path + "/backfill/runs/" + run + "/retry", admin, true, Map.of()));
        drain(path, admin, true, run);
        assertThat(liveGrants(target, locked)).isEqualTo(1);
        assertThat(liveGrants(target, late)).isZero();
        assertThat(grants(target)).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT attempts FROM namespace_enrollment_backfill_item WHERE user_id = ?
                  AND preview_id = (SELECT preview_id FROM namespace_enrollment_backfill_run WHERE id = ?)
                """, Integer.class, locked, Long.parseLong(run))).isEqualTo(4);
        var retryAudit = data(getAs(path + "/audit?action=NAMESPACE_ENROLLMENT_BACKFILL_RETRIED", admin, true));
        assertThat(retryAudit.get("total").asLong()).isEqualTo(1);
        assertThat(json.readTree(retryAudit.get("items").get(0).get("detail").asText()).get("requeuedItems").asInt()).isEqualTo(1);

        String stopped = selectAndConfirm(path, admin, active, late);
        jdbc.update("DELETE FROM user_role_binding WHERE user_id = ?", admin);
        backfill.drain();
        getAs(path + "/backfill/runs/" + stopped, admin, true).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT stop_reason FROM namespace_enrollment_backfill_run WHERE id = ?",
                String.class, Long.parseLong(stopped))).isEqualTo("ACTOR_AUTHORITY_LOST");
        assertThat(liveGrants(target, late)).isZero();
    }

    @Test
    void policyPauseInvalidatesPreviewsAndStopsConfirmedPendingWorkWithoutAddingGrants() throws Exception {
        String admin = superAdmin();
        String employee = user("paused-employee");
        long target = team(admin);
        var active = createActive(ADMIN, admin, true, ALL_ACCOUNTS, target);
        String path = ADMIN + "/policies/" + active.get("id").asLong();
        var stale = data(postAs(path + "/backfill/previews", admin, true,
                Map.of("version", version(active), "selection", "SELECTED", "userIds", List.of(employee))));
        String run = selectAndConfirm(path, admin, active, employee);
        data(postAs(path + "/pause", admin, true, Map.of("version", version(active))));
        postAs(path + "/backfill/previews/" + stale.get("id").asText() + "/confirm", admin, true, Map.of("confirmed", true))
                .andExpect(status().isConflict());
        var result = drain(path, admin, true, run);
        assertThat(result.get("status").asText()).isEqualTo("STOPPED");
        assertThat(item(result, employee).get("reason").asText()).isEqualTo("POLICY_CHANGED");
        assertThat(grants(target)).isZero();
    }

    private String selectAndConfirm(String path, String actor, JsonNode active, String... users) throws Exception {
        var preview = data(postAs(path + "/backfill/previews", actor, true,
                Map.of("version", version(active), "selection", "SELECTED", "userIds", List.of(users))));
        return data(postAs(path + "/backfill/previews/" + preview.get("id").asText() + "/confirm", actor, true,
                Map.of("confirmed", true))).get("id").asText();
    }

    private JsonNode drain(String path, String actor, boolean admin, String run) throws Exception {
        String url = path + "/backfill/runs/" + run + "?size=100";
        for (int batch = 0; batch < 12; batch++) {
            backfill.drain();
            var result = data(getAs(url, actor, admin));
            if (Set.of("COMPLETED", "STOPPED").contains(result.get("status").asText())) {
                return result;
            }
        }
        throw new AssertionError("Backfill did not reach a terminal state");
    }

    private JsonNode createActive(String base, String actor, boolean admin, String audience, long target) throws Exception {
        var draft = data(postAs(base + "/policies", actor, admin, policy(audience, target)));
        return data(postAs(base + "/policies/" + draft.get("id").asLong() + "/enable", actor, admin,
                Map.of("version", version(draft))));
    }

    private ResultActions postAs(String path, String actor, boolean admin, Map<String, ?> body) throws Exception {
        return mvc.perform(post(path).with(csrf()).with(authentication(auth(actor, admin))).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)));
    }

    private ResultActions getAs(String path, String actor, boolean admin) throws Exception {
        return mvc.perform(get(path).with(authentication(auth(actor, admin))));
    }

    private JsonNode data(ResultActions request) throws Exception {
        return json.readTree(request.andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("data");
    }

    private static JsonNode item(JsonNode response, String user) {
        for (var item : response.get("items")) {
            if (item.get("userId").asText().equals(user)) {
                return item;
            }
        }
        throw new AssertionError("Missing expected enrollment item");
    }

    private static long version(JsonNode policy) {
        return policy.get("version").asLong();
    }

    private static Map<String, ?> policy(String audience, long target) {
        return Map.of("audience", audience, "targetNamespaceIds", List.of(target), "confirmAllAccounts", audience.equals(ALL_ACCOUNTS));
    }

    private static UsernamePasswordAuthenticationToken auth(String user, boolean admin) {
        String role = admin ? "SUPER_ADMIN" : "USER";
        return new UsernamePasswordAuthenticationToken(new PlatformPrincipal(user, user, null, null, "github", Set.of(role)),
                null, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }

    private String user(String label) {
        String id = unique(label);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES (?, ?)", id, label);
        return id;
    }

    private String superAdmin() {
        String user = user("platform-admin");
        jdbc.update("INSERT INTO user_role_binding (user_id, role_id) SELECT ?, id FROM role WHERE code = 'SUPER_ADMIN'", user);
        return user;
    }

    private String organization(String owner) {
        String org = unique("org");
        jdbc.update("INSERT INTO organization (id, slug, display_name, created_by) VALUES (?, ?, ?, ?)", org, org, org, owner);
        allowOrg(org, owner, "ORG_OWNER");
        return org;
    }

    private void allowOrg(String org, String user, String role) {
        organizationMember(org, user);
        jdbc.update("""
                INSERT INTO organization_role_binding (id, organization_id, user_id, role, created_by) VALUES (?, ?, ?, ?, ?)
                """, unique("binding"), org, user, role, user);
    }

    private void organizationMember(String org, String user) {
        jdbc.update("""
                INSERT INTO organization_membership (id, organization_id, user_id, status, source_type, activated_at)
                VALUES (?, ?, ?, 'ACTIVE', 'MANUAL', clock_timestamp())
                """, unique("member"), org, user);
    }

    private String connection(String org, String actor) {
        String connection = unique("oidc");
        String revision = unique("revision");
        jdbc.update("""
                INSERT INTO login_connection (id, public_handle, scope_type, organization_id, display_name, adapter_key, created_by)
                VALUES (?, ?, 'ORGANIZATION', ?, 'Fixture OIDC', 'oidc-standard', ?)
                """, connection, connection, org, actor);
        jdbc.update("""
                INSERT INTO login_connection_revision (id, connection_id, revision, adapter_contract_version, config_schema_version,
                    capabilities, typed_config, created_by) VALUES (?, ?, 1, '1.0', 1, '[]', jsonb_build_object('issuer', CAST(? AS text),
                    'clientId', 'fixture-client'), ?)
                """, revision, connection, ISSUER, actor);
        jdbc.update("UPDATE login_connection SET status = 'ACTIVE', active_revision_id = ? WHERE id = ?", revision, connection);
        return connection;
    }

    private void bind(String org, String connection, String user) {
        jdbc.update("""
                INSERT INTO external_identity (id, organization_id, connection_id, issuer, subject_type, subject_value, user_id,
                    last_authenticated_at) VALUES (?, ?, ?, ?, 'oidc', ?, ?, clock_timestamp())
                """, unique("identity"), org, connection, ISSUER, unique("subject"), user);
    }

    private long team(String owner) {
        String slug = unique("team");
        long id = jdbc.queryForObject("INSERT INTO namespace (slug, display_name, type, created_by) VALUES (?, ?, 'TEAM', ?) RETURNING id",
                Long.class, slug, slug, owner);
        member(id, owner, "OWNER");
        return id;
    }

    private void member(long namespace, String user, String role) {
        jdbc.update("INSERT INTO namespace_member (namespace_id, user_id, role) VALUES (?, ?, ?)", namespace, user, role);
    }

    private long grants(long target) {
        return jdbc.queryForObject("SELECT count(*) FROM namespace_enrollment_grant WHERE namespace_id = ?", Long.class, target);
    }

    private long liveGrants(long target, String user) {
        return jdbc.queryForObject("SELECT count(*) FROM namespace_enrollment_effective_grant WHERE namespace_id = ? AND user_id = ?",
                Long.class, target, user);
    }

    private static String unique(String label) {
        return label + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static String orgBase(String org) {
        return "/api/v1/organizations/" + org + "/namespace-enrollment";
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while coordinating row lock", ex);
        }
    }
}
