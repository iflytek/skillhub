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
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceService;
import com.iflytek.skillhub.repository.NamespaceEnrollmentBackfillRepository;
import com.iflytek.skillhub.repository.NamespaceEnrollmentPolicyRepository;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.service.AuthMethodCatalog;
import com.iflytek.skillhub.service.NamespaceEnrollmentBackfillService;
import com.iflytek.skillhub.service.NamespaceEnrollmentGate;
import com.iflytek.skillhub.service.NamespaceEnrollmentGrantService;
import com.iflytek.skillhub.service.NamespaceEnrollmentPolicyService;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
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
    @Autowired NamespaceService namespaces;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean ObjectStorageService storage;
    @MockitoBean SearchRebuildService searchRebuild;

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
    void historicalReadsRequireOwnershipOfEveryStoredTeam() throws Exception {
        String owner = user("history-owner");
        String employee = user("history-employee");
        String org = organization(owner);
        organizationMember(org, employee);
        bind(org, connection(org, owner), employee);
        long retained = team(owner);
        long removed = team(owner);
        String base = orgBase(org);
        var draft = data(postAs(base + "/policies", owner, false,
                Map.of("audience", ORGANIZATION, "targetNamespaceIds", List.of(retained, removed))));
        String path = base + "/policies/" + draft.path("id").asLong();
        var active = data(postAs(path + "/enable", owner, false, Map.of("version", version(draft))));
        var preview = data(postAs(path + "/backfill/previews", owner, false,
                Map.of("version", version(active), "selection", "SELECTED", "userIds", List.of(employee))));
        String previewPath = path + "/backfill/previews/" + preview.path("id").asText();
        String runId = data(postAs(previewPath + "/confirm", owner, false, Map.of("confirmed", true))).path("id").asText();
        assertThat(drain(path, owner, false, runId).path("total").asInt()).isEqualTo(2);
        String runs = path + "/backfill/runs";
        String auditPath = path + "/audit";
        getAs(auditPath, owner, false).andExpect(status().isOk());
        getAs(previewPath, owner, false).andExpect(status().isOk());

        var impact = data(postAs(path + "/impact-preview", owner, false, Map.of("version", version(active),
                "action", "UPDATE", "targetNamespaceIds", List.of(retained))));
        var updated = data(postAs(path + "/impact-confirm", owner, false, Map.of("version", version(active),
                "previewId", impact.path("previewId").asText(), "confirmed", true)));
        namespaces.deleteNamespace(removed, owner);

        getAs(path, owner, false).andExpect(status().isOk());
        getAs(runs, owner, false).andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        getAs(runs + "/" + runId, owner, false).andExpect(status().isForbidden());
        getAs(previewPath, owner, false).andExpect(status().isForbidden());
        getAs(auditPath, owner, false).andExpect(status().isForbidden());
        assertThat(grants(removed)).isEqualTo(1);

        archive(path, owner, updated);
        getAs(path, owner, false).andExpect(status().isForbidden());
        getAs(base + "/policies", owner, false).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.policies").isEmpty());
    }

    @Test
    void locallyDisabledWorkerLeavesSharedRunForEnabledWorker(
            @Autowired NamespaceEnrollmentPolicyService policies,
            @Autowired NamespaceEnrollmentPolicyRepository policyRepository,
            @Autowired NamespaceEnrollmentBackfillRepository backfillRepository,
            @Autowired NamespaceEnrollmentGrantService ledger,
            @Autowired NamespaceEnrollmentGate enabledGate,
            @Autowired NamespaceAccessService access,
            @Autowired AuthMethodCatalog authentication) throws Exception {
        String admin = superAdmin();
        String eligible = user("enabled-worker");
        String stale = user("old-epoch");
        long namespace = team(admin);
        var active = createActive(ADMIN, admin, true, ALL_ACCOUNTS, namespace);
        String path = ADMIN + "/policies/" + active.path("id").asLong();
        String run = selectAndConfirm(path, admin, active, eligible);
        var disabledGate = new NamespaceEnrollmentGate(jdbc, false);
        var disabledWorker = new NamespaceEnrollmentBackfillService(policies, policyRepository, backfillRepository,
                ledger, disabledGate, access, authentication, transactions);

        disabledWorker.drain();

        getAs(path + "/backfill/runs/" + run, admin, true).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING"));
        assertThat(liveGrants(namespace, eligible)).isZero();
        assertThat(item(drain(path, admin, true, run), eligible).path("status").asText()).isEqualTo("GRANTED");

        String oldEpochRun = selectAndConfirm(path, admin, active, stale);
        disabledGate.synchronizeConfiguration();
        enabledGate.synchronizeConfiguration();
        assertThat(drain(path, admin, true, oldEpochRun).path("status").asText()).isEqualTo("STOPPED");
        assertThat(liveGrants(namespace, stale)).isZero();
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
        String previewUrl = path + "/backfill/previews/" + preview.path("id").asText();
        var firstPage = data(getAs(previewUrl + "?page=0&size=1", admin, true));
        var secondPage = data(getAs(previewUrl + "?page=1&size=1", admin, true));
        assertThat(firstPage.path("items").size()).isEqualTo(1);
        assertThat(secondPage.path("items").size()).isEqualTo(1);
        assertThat(firstPage.path("items")).isNotEqualTo(secondPage.path("items"));
        var counts = preview.path("statusCounts");
        assertThat(firstPage.path("statusCounts")).isEqualTo(counts);
        assertThat(secondPage.path("statusCounts")).isEqualTo(counts);
        assertThat(counts.path("PENDING").asLong()).isPositive();
        assertThat(counts.path("EXISTING_ACCESS").asLong()).isPositive();
        assertThat(counts.path("SKIPPED").asLong()).isPositive();
        long counted = 0;
        for (var count : counts) {
            counted += count.asLong();
        }
        assertThat(counted).isEqualTo(preview.path("total").asLong());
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
        assertThat(selected.path("statusCounts").path("REAPPROVAL_REQUIRED").asLong()).isEqualTo(1);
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
    void expiredPreviewIsReadableForOneDayAndConfirmedHistorySurvivesCleanup() throws Exception {
        String owner = user("retention-owner");
        String employee = user("retention-employee");
        String org = organization(owner);
        organizationMember(org, employee);
        bind(org, connection(org, owner), employee);
        long target = team(owner);
        var active = createActive(orgBase(org), owner, false, ORGANIZATION, target);
        String path = orgBase(org) + "/policies/" + active.path("id").asLong();
        String previews = path + "/backfill/previews/";
        UUID abandoned = selectedPreview(path, owner, false, active, employee);
        var approval = Map.of("confirmed", true);

        assertThat(jdbc.queryForObject("""
                SELECT EXTRACT(EPOCH FROM expires_at - created_at)::integer
                FROM namespace_enrollment_backfill_preview WHERE id = ?
                """, Integer.class, abandoned)).isEqualTo(1800);
        getAs(previews + abandoned, owner, false).andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1));
        agePreview(abandoned, "1 second");
        getAs(previews + abandoned, owner, false).andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1));
        postAs(previews + abandoned + "/confirm", owner, false, approval).andExpect(status().isConflict());
        agePreview(abandoned, "23 hours 59 minutes");
        backfill.cleanupExpiredPreviews();
        assertThat(previewExists(abandoned)).isTrue();
        assertThat(previewItems(abandoned)).isEqualTo(1);
        getAs(previews + abandoned, owner, false).andExpect(status().isOk());
        assertThat(grants(target)).isZero();

        UUID confirmed = selectedPreview(path, owner, false, active, employee);
        String run = data(postAs(previews + confirmed + "/confirm", owner, false, approval)).path("id").asText();
        assertThat(item(drain(path, owner, false, run), employee).path("status").asText()).isEqualTo("GRANTED");
        archive(path, owner, active);
        String runUrl = path + "/backfill/runs/" + run;
        var historicalResult = data(getAs(runUrl, owner, false));
        var audit = data(getAs(path + "/audit", owner, false));
        assertThat(audit.path("items")).anySatisfy(event ->
                assertThat(event.path("action").asText()).isEqualTo("NAMESPACE_ENROLLMENT_BACKFILL_CONFIRMED"));

        agePreview(abandoned, "24 hours");
        agePreview(confirmed, "48 hours");
        getAs(previews + abandoned, owner, false).andExpect(status().isNotFound());
        postAs(previews + abandoned + "/confirm", owner, false, approval).andExpect(status().isNotFound());
        assertThat(previewItems(abandoned)).isEqualTo(1);
        backfill.cleanupExpiredPreviews();

        assertThat(previewExists(abandoned)).isFalse();
        assertThat(previewItems(abandoned)).isZero();
        getAs(previews + confirmed, owner, false).andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1));
        assertThat(data(getAs(runUrl, owner, false))).isEqualTo(historicalResult);
        assertThat(data(postAs(previews + confirmed + "/confirm", owner, false, approval))).isEqualTo(historicalResult);
        assertThat(data(getAs(path + "/audit", owner, false))).isEqualTo(audit);
        assertThat(grants(target)).isEqualTo(1);
        assertThat(liveGrants(target, employee)).isZero();
    }

    @Test
    void cleanupLimitsBothPreviewsAndItemsPerPass() throws Exception {
        String admin = superAdmin();
        String employee = user("cleanup-employee");
        long target = team(admin);
        var active = createActive(ADMIN, admin, true, ALL_ACCOUNTS, target);
        long policy = active.path("id").asLong();
        String path = ADMIN + "/policies/" + policy;
        UUID first = selectedPreview(path, admin, true, active, employee);
        UUID second = selectedPreview(path, admin, true, active, employee);
        agePreview(first, "26 hours");
        agePreview(second, "25 hours");
        for (UUID id : List.of(first, second)) {
            jdbc.update("""
                    INSERT INTO namespace_enrollment_backfill_item (preview_id, user_id, username, namespace_id, status)
                    SELECT ?, 'cleanup-candidate-' || n, 'Candidate', ?, 'PENDING' FROM generate_series(1, 300) AS n
                    """, id, target);
        }
        jdbc.update("""
                INSERT INTO namespace_enrollment_backfill_preview
                    (id, policy_id, revision, actor_id, selection, enrollment_epoch, created_at, expires_at)
                SELECT gen_random_uuid(), p.policy_id, p.revision, p.actor_id, p.selection, p.enrollment_epoch,
                    p.created_at, clock_timestamp() - INTERVAL '24 hours'
                FROM namespace_enrollment_backfill_preview p CROSS JOIN generate_series(1, 17) WHERE p.id = ?
                """, first);

        backfill.cleanupExpiredPreviews();

        assertThat(previewExists(first)).isFalse();
        assertThat(previewItems(first)).isZero();
        assertThat(previewExists(second)).isTrue();
        assertThat(previewItems(second)).isEqualTo(102);
        String partial = path + "/backfill/previews/" + second;
        getAs(partial, admin, true).andExpect(status().isNotFound());
        postAs(partial + "/confirm", admin, true, Map.of("confirmed", true)).andExpect(status().isNotFound());

        backfill.cleanupExpiredPreviews();

        assertThat(previewItems(second)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM namespace_enrollment_backfill_preview WHERE policy_id = ?",
                Long.class, policy)).isEqualTo(2);

        backfill.cleanupExpiredPreviews();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM namespace_enrollment_backfill_preview WHERE policy_id = ?",
                Long.class, policy)).isZero();
        assertThat(grants(target)).isZero();
    }

    @Test
    void cleanupSkipsLockedPreviewAndConfirmationSeesRunCommittedBeforeLockRelease() throws Exception {
        String admin = superAdmin();
        String employee = user("cleanup-locked-employee");
        long target = team(admin);
        var active = createActive(ADMIN, admin, true, ALL_ACCOUNTS, target);
        String path = ADMIN + "/policies/" + active.path("id").asLong();
        UUID locked = selectedPreview(path, admin, true, active, employee);
        UUID unlocked = selectedPreview(path, admin, true, active, employee);
        agePreview(locked, "26 hours");
        agePreview(unlocked, "25 hours");

        var lockingBackend = new CompletableFuture<Integer>();
        var release = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var existingConfirmation = workers.submit(() -> new TransactionTemplate(transactions).execute(ignored -> {
                jdbc.queryForObject("SELECT id FROM namespace_enrollment_backfill_preview WHERE id = ? FOR UPDATE",
                        UUID.class, locked);
                lockingBackend.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                await(release);
                return jdbc.queryForObject("INSERT INTO namespace_enrollment_backfill_run (preview_id) VALUES (?) RETURNING id",
                        Long.class, locked);
            }));
            try {
                int pid = lockingBackend.get(5, TimeUnit.SECONDS);
                backfill.cleanupExpiredPreviews();
                assertThat(previewItems(locked)).isEqualTo(1);
                assertThat(previewExists(unlocked)).isFalse();

                String confirmationUrl = path + "/backfill/previews/" + locked + "/confirm";
                var replay = workers.submit(() -> data(postAs(confirmationUrl, admin, true, Map.of("confirmed", true))));
                Awaitility.await().atMost(Duration.ofSeconds(3)).until(() -> jdbc.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM pg_locks WHERE NOT granted AND ? = ANY(pg_blocking_pids(pid)))
                        """, Boolean.class, pid));
                release.countDown();

                var response = replay.get(5, TimeUnit.SECONDS);
                assertThat(response.path("id").asText()).isEqualTo(existingConfirmation.get(5, TimeUnit.SECONDS).toString());
                assertThat(response.path("status").asText()).isEqualTo("PENDING");
                assertThat(response.path("total").asInt()).isEqualTo(1);
            } finally {
                release.countDown();
            }
        }

        backfill.cleanupExpiredPreviews();
        assertThat(previewItems(locked)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM namespace_enrollment_backfill_run WHERE preview_id = ?",
                Long.class, locked)).isEqualTo(1);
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
        UUID preview = jdbc.queryForObject("SELECT preview_id FROM namespace_enrollment_backfill_run WHERE id = ?",
                UUID.class, Long.parseLong(run));
        agePreview(preview, "48 hours");
        backfill.cleanupExpiredPreviews();
        assertThat(previewItems(preview)).isEqualTo(2);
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

    @Test
    void replacementOnlyRestoresSharedTeamGrantsWithContinuousIdentityAndPreservesTheOldLedger() throws Exception {
        String owner = user("replacement-owner");
        String org = organization(owner);
        String base = orgBase(org);
        String eligible = user("replacement-eligible");
        String revoked = user("replacement-revoked");
        String returned = user("replacement-returned");
        String rebound = user("replacement-rebound");
        String manual = user("replacement-manual");
        String unproven = user("replacement-unproven");
        String changedAfterConfirm = user("replacement-changed");
        String changedBeforeRetry = user("replacement-retry");
        String connection = connection(org, owner);
        var employees = List.of(eligible, revoked, returned, rebound, manual, unproven, changedAfterConfirm, changedBeforeRetry);
        for (String employee : employees) {
            organizationMember(org, employee);
            bind(org, connection, employee);
        }
        long shared = team(owner);
        long removed = team(owner);
        long oldOnly = team(owner);
        long added = team(owner);
        var draft = data(postAs(base + "/policies", owner, false,
                Map.of("audience", ORGANIZATION, "targetNamespaceIds", List.of(shared, removed, oldOnly))));
        long predecessor = draft.path("id").asLong();
        String oldPath = base + "/policies/" + predecessor;
        var active = data(postAs(oldPath + "/enable", owner, false, Map.of("version", version(draft))));
        String firstRun = selectAndConfirm(oldPath, owner, active, employees.toArray(String[]::new));
        drain(oldPath, owner, false, firstRun);
        assertThat(grants(shared)).isEqualTo(employees.size());
        long revokedGrant = jdbc.queryForObject("""
                SELECT id FROM namespace_enrollment_grant WHERE policy_id = ? AND namespace_id = ? AND user_id = ?
                """, Long.class, predecessor, shared, revoked);
        data(postAs(oldPath + "/grants/" + revokedGrant + "/revoke", owner, false, Map.of("version", version(active))));
        var changed = data(postAs(oldPath + "/impact-preview", owner, false, Map.of("version", version(active),
                "action", "UPDATE", "targetNamespaceIds", List.of(shared, oldOnly))));
        var reduced = data(postAs(oldPath + "/impact-confirm", owner, false, Map.of("version", version(active),
                "previewId", changed.path("previewId").asText(), "confirmed", true)));
        var archived = archive(oldPath, owner, reduced);
        restoreSameMembership(org, returned);
        jdbc.update("UPDATE external_identity SET status = 'REVOKED' WHERE connection_id = ? AND user_id = ?", connection, rebound);
        bind(org, connection(org, owner), rebound);
        member(shared, manual, "ADMIN");
        jdbc.update("""
                UPDATE namespace_enrollment_grant SET organization_member_id = NULL, membership_lifecycle = NULL,
                    external_identity_id = NULL, external_identity_lifecycle = NULL, source_key = NULL
                 WHERE policy_id = ? AND namespace_id = ? AND user_id = ?
                """, predecessor, shared, unproven);

        var successor = data(postAs(base + "/policies", owner, false, Map.of("audience", ORGANIZATION,
                "targetNamespaceIds", List.of(shared, removed, added), "predecessorPolicyId", predecessor,
                "predecessorPolicyVersion", version(archived))));
        assertThat(successor.path("predecessorPolicyId").asLong()).isEqualTo(predecessor);
        String newPath = base + "/policies/" + successor.path("id").asLong();
        var enabled = data(postAs(newPath + "/enable", owner, false, Map.of("version", version(successor))));
        var preview = data(postAs(newPath + "/backfill/previews", owner, false,
                Map.of("version", version(enabled), "selection", "REPLACEMENT")));
        assertThat(preview.path("predecessorPolicyId").asLong()).isEqualTo(predecessor);
        assertThat(preview.path("predecessorPolicyVersion").asLong()).isEqualTo(version(archived));
        assertThat(preview.path("total").asInt()).isEqualTo(employees.size());
        for (var row : preview.path("items")) {
            assertThat(row.path("namespaceId").asLong()).isEqualTo(shared);
        }
        assertThat(item(preview, eligible).path("status").asText()).isEqualTo("PENDING");
        assertThat(item(preview, changedAfterConfirm).path("status").asText()).isEqualTo("PENDING");
        assertThat(item(preview, changedBeforeRetry).path("status").asText()).isEqualTo("PENDING");
        assertThat(item(preview, manual).path("status").asText()).isEqualTo("EXISTING_ACCESS");
        assertThat(item(preview, revoked).path("status").asText()).isEqualTo("REAPPROVAL_REQUIRED");
        for (String excluded : List.of(returned, rebound, unproven)) {
            assertThat(item(preview, excluded).path("status").asText()).isIn("REAPPROVAL_REQUIRED", "SKIPPED");
            assertThat(item(preview, excluded).path("reason").asText()).isNotBlank();
        }
        assertThat(grants(shared)).isEqualTo(employees.size());
        assertThat(liveGrants(shared, eligible)).isZero();
        String confirm = newPath + "/backfill/previews/" + preview.path("id").asText() + "/confirm";
        postAs(confirm, owner, false, Map.of("confirmed", true, "reapprovedUserIds", List.of(revoked)))
                .andExpect(status().isBadRequest());
        String runId = data(postAs(confirm, owner, false, Map.of("confirmed", true))).path("id").asText();
        assertThat(data(postAs(confirm, owner, false, Map.of("confirmed", true))).path("id").asText()).isEqualTo(runId);
        restoreSameMembership(org, changedAfterConfirm);
        var acquired = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        JsonNode run;
        try (var locker = Executors.newVirtualThreadPerTaskExecutor()) {
            var lock = locker.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(ignored -> {
                jdbc.queryForObject("SELECT id FROM user_account WHERE id = ? FOR UPDATE", String.class, changedBeforeRetry);
                acquired.countDown();
                await(release);
            }));
            try {
                await(acquired);
                run = drain(newPath, owner, false, runId);
                assertThat(item(run, changedBeforeRetry).path("status").asText()).isEqualTo("FAILED");
                assertThat(run.path("retryable").asBoolean()).isTrue();
            } finally {
                release.countDown();
            }
            lock.get(5, TimeUnit.SECONDS);
        }
        restoreSameMembership(org, changedBeforeRetry);
        data(postAs(newPath + "/backfill/runs/" + runId + "/retry", owner, false, Map.of()));
        run = drain(newPath, owner, false, runId);
        assertThat(item(run, changedBeforeRetry).path("status").asText()).isIn("REAPPROVAL_REQUIRED", "SKIPPED");
        assertThat(item(run, eligible).path("status").asText()).isEqualTo("GRANTED");
        assertThat(item(run, changedAfterConfirm).path("status").asText()).isIn("REAPPROVAL_REQUIRED", "SKIPPED");
        assertThat(liveGrants(shared, eligible)).isEqualTo(1);
        for (String excluded : List.of(revoked, returned, rebound, manual, unproven, changedAfterConfirm, changedBeforeRetry)) {
            assertThat(liveGrants(shared, excluded)).isZero();
        }
        assertThat(grants(removed)).isEqualTo(employees.size());
        assertThat(grants(oldOnly)).isEqualTo(employees.size());
        assertThat(grants(added)).isZero();
        assertThat(jdbc.queryForObject("SELECT role FROM namespace_member WHERE namespace_id = ? AND user_id = ?",
                String.class, shared, manual)).isEqualTo("ADMIN");
        assertThat(jdbc.queryForObject("SELECT termination_reason FROM namespace_enrollment_grant WHERE id = ?",
                String.class, revokedGrant)).isEqualTo("ADMIN_REVOKED");
        assertThat(jdbc.queryForObject("""
                SELECT termination_reason FROM namespace_enrollment_grant WHERE policy_id = ? AND namespace_id = ? AND user_id = ?
                """, String.class, predecessor, shared, eligible)).isEqualTo("POLICY_ARCHIVED");
        var audit = data(getAs(newPath + "/audit?userId=" + eligible + "&action=NAMESPACE_ENROLLMENT_GRANTED", owner, false));
        assertThat(audit.path("total").asInt()).isEqualTo(1);
        var detail = json.readTree(audit.path("items").get(0).path("detail").asText());
        assertThat(detail.path("revision").asLong()).isEqualTo(version(enabled));
        assertThat(detail.path("predecessorPolicyId").asLong()).isEqualTo(predecessor);
        assertThat(detail.path("predecessorPolicyVersion").asLong()).isEqualTo(version(archived));
        assertThat(detail.path("predecessorGrantId").asLong()).isEqualTo(jdbc.queryForObject("""
                SELECT id FROM namespace_enrollment_grant WHERE policy_id = ? AND namespace_id = ? AND user_id = ?
                """, Long.class, predecessor, shared, eligible));
    }

    @Test
    void replacementPredecessorMustBeAnArchivedRevisionInsideTheOrganization() throws Exception {
        String owner = user("replacement-scope-owner");
        String org = organization(owner);
        String foreignOrg = organization(owner);
        long oldTeam = team(owner);
        long newTeam = team(owner);
        var active = createActive(orgBase(org), owner, false, ORGANIZATION, oldTeam);
        long predecessor = active.path("id").asLong();
        String oldPath = orgBase(org) + "/policies/" + predecessor;
        postAs(orgBase(org) + "/policies", owner, false, Map.of("audience", ORGANIZATION,
                "targetNamespaceIds", List.of(newTeam), "predecessorPolicyId", predecessor,
                "predecessorPolicyVersion", version(active))).andExpect(status().is4xxClientError());
        var archived = archive(oldPath, owner, active);
        postAs(orgBase(org) + "/policies", owner, false, Map.of("audience", ORGANIZATION,
                "targetNamespaceIds", List.of(oldTeam), "predecessorPolicyId", predecessor,
                "predecessorPolicyVersion", version(active))).andExpect(status().is4xxClientError());
        postAs(orgBase(foreignOrg) + "/policies", owner, false, Map.of("audience", ORGANIZATION,
                "targetNamespaceIds", List.of(oldTeam), "predecessorPolicyId", predecessor,
                "predecessorPolicyVersion", version(archived))).andExpect(status().is4xxClientError());
    }

    private JsonNode archive(String path, String owner, JsonNode active) throws Exception {
        var impact = data(postAs(path + "/impact-preview", owner, false,
                Map.of("version", version(active), "action", "ARCHIVE")));
        return data(postAs(path + "/impact-confirm", owner, false, Map.of("version", version(active),
                "previewId", impact.path("previewId").asText(), "confirmed", true)));
    }

    private void restoreSameMembership(String org, String employee) {
        for (String status : List.of("DEPROVISIONED", "ACTIVE")) {
            jdbc.update("UPDATE organization_membership SET status = ? WHERE organization_id = ? AND user_id = ?",
                    status, org, employee);
        }
    }

    private String selectAndConfirm(String path, String actor, JsonNode active, String... users) throws Exception {
        UUID preview = selectedPreview(path, actor, true, active, users);
        return data(postAs(path + "/backfill/previews/" + preview + "/confirm", actor, true,
                Map.of("confirmed", true))).get("id").asText();
    }

    private UUID selectedPreview(String path, String actor, boolean admin, JsonNode active, String... users) throws Exception {
        var preview = data(postAs(path + "/backfill/previews", actor, admin,
                Map.of("version", version(active), "selection", "SELECTED", "userIds", List.of(users))));
        return UUID.fromString(preview.path("id").asText());
    }

    private void agePreview(UUID preview, String age) {
        jdbc.update("""
                UPDATE namespace_enrollment_backfill_preview SET expires_at = clock_timestamp() - CAST(? AS interval)
                WHERE id = ?
                """, age, preview);
    }

    private boolean previewExists(UUID preview) {
        return jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM namespace_enrollment_backfill_preview WHERE id = ?)",
                Boolean.class, preview);
    }

    private long previewItems(UUID preview) {
        return jdbc.queryForObject("SELECT count(*) FROM namespace_enrollment_backfill_item WHERE preview_id = ?",
                Long.class, preview);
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
