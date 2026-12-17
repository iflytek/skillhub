package com.iflytek.skillhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.connection.cas.CasAccessProperties;
import com.iflytek.skillhub.auth.connection.cas.CasConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.ldap.LdapAccessProperties;
import com.iflytek.skillhub.auth.connection.ldap.LdapConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryType;
import com.iflytek.skillhub.auth.connection.oidc.EnterpriseOidcProperties;
import com.iflytek.skillhub.auth.connection.oidc.OidcConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.config.IdentityCoreProperties;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.config.DirectoryProvisioningProperties;
import com.iflytek.skillhub.config.FeishuDirectoryProperties;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.organization.DirectoryConnection;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationRole;
import com.iflytek.skillhub.domain.organization.OrganizationRoleBinding;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository;
import com.iflytek.skillhub.repository.LoginConnectionProbeRepository.ProbeOutcome;
import com.iflytek.skillhub.repository.OrganizationOnboardingOverviewQueryRepository;
import com.iflytek.skillhub.service.EnterpriseConnectionAppService;
import com.iflytek.skillhub.service.EnterpriseLoginDiscoveryService;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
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
        "skillhub.enterprise.oidc.enabled=true",
        "skillhub.enterprise.oidc-login-enabled=true",
        "skillhub.identity.core.mode=ACTIVE"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
@Testcontainers
class OrganizationOnboardingOverviewIntegrationTest {
    private static final String APP_ID = "cli_overview_fixture";
    private static final String APP_SECRET = "fixture-app-secret";
    private static final String DIRECTORY_HASH = "e".repeat(64);
    private static final String SESSION_HASH = "f".repeat(64);
    private static final String SUBJECT = "fixture-opaque-oidc-subject";
    private static final String ISSUER = "https://issuer.example.test";
    private static final String KEY_ID = "fixture-envelope-key";
    private static final Instant HISTORY = Instant.parse("2026-01-15T10:00:00Z");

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
    @Autowired EntityManager entities;
    @Autowired TransactionTemplate transaction;
    @Autowired DirectoryProvisioningProperties directory;
    @Autowired FeishuDirectoryProperties feishu;
    @Autowired EnterpriseIdentityRolloutProperties rollout;
    @Autowired EnterpriseOidcProperties oidc;
    @Autowired LdapAccessProperties ldap;
    @Autowired CasAccessProperties cas;
    @Autowired IdentityCoreProperties core;
    @Autowired LoginConnectionProbeRepository probes;
    @Autowired EnterpriseLoginDiscoveryService discovery;
    @Autowired EnterpriseConnectionAppService connections;
    @Autowired Clock clock;
    @MockitoSpyBean JdbcTemplate jdbc;
    @MockitoSpyBean NamedParameterJdbcTemplate namedJdbc;
    @MockitoSpyBean OrganizationOnboardingOverviewQueryRepository overviewQueries;
    @MockitoBean ObjectStorageService storage;
    @MockitoBean SearchRebuildService searchRebuild;

    @AfterEach
    void restoreRollouts() {
        directory.setEnabled(false);
        directory.setGroupsEnabled(false);
        directory.setOrganizationAllowlist(Set.of());
        feishu.setEnabled(false);
        feishu.setOrganizationId("");
        feishu.setAppId("");
        feishu.setAppSecret("");
        rollout.setOidcLoginEnabled(true);
        rollout.setOrganizationAllowlist(Set.of());
        oidc.setEnabled(true);
        ldap.setEnabled(false);
        ldap.setAllowedOrganizations(Set.of());
        ldap.setApprovedEndpoints(Map.of());
        cas.setEnabled(false);
        cas.setAllowedOrganizations(Set.of());
        cas.setApprovedEndpoints(Map.of());
        cas.setPublicBaseUrl("");
        core.setMode(IdentityCoreMode.ACTIVE);
    }

    @Test
    void newOrganizationShowsAuthorizedEmptySectionsAndRejectsUnauthenticatedAndForeignViewers() throws Exception {
        Tenant tenant = tenant();
        Tenant other = tenant();
        enableRollouts(tenant);
        mvc.perform(get(tenant.path())).andExpect(status().isUnauthorized());
        request(tenant, other.admin()).andExpect(status().isForbidden()).andExpect(jsonPath("$.data.login").doesNotExist());
        request(other, tenant.admin(), Set.of("SUPER_ADMIN")).andExpect(status().isForbidden());

        request(tenant, tenant.admin()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.login.unavailable").value(false))
                .andExpect(jsonPath("$.data.login.available").value(true))
                .andExpect(jsonPath("$.data.login.canManage").value(true))
                .andExpect(jsonPath("$.data.login.canRotateSecrets").value(false))
                .andExpect(jsonPath("$.data.login.connections").isEmpty())
                .andExpect(jsonPath("$.data.directory.scimEnabled").value(true))
                .andExpect(jsonPath("$.data.directory.feishuEnabled").value(true))
                .andExpect(jsonPath("$.data.directory.canManage").value(true))
                .andExpect(jsonPath("$.data.directory.sources").isEmpty())
                .andExpect(jsonPath("$.data.firstLogin.registrationEnabled").value(true))
                .andExpect(jsonPath("$.data.firstLogin.eligibleCount").value(0))
                .andExpect(jsonPath("$.data.firstLogin.pendingCount").value(0))
                .andExpect(jsonPath("$.data.entitlements.canManage").value(false))
                .andExpect(jsonPath("$.data.entitlements.mappings").isEmpty());

        request(tenant, tenant.secrets()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.login.canManage").value(false))
                .andExpect(jsonPath("$.data.login.canRotateSecrets").value(true))
                .andExpect(jsonPath("$.data.directory.canManage").value(false))
                .andExpect(jsonPath("$.data.directory.canRotateSecrets").value(true))
                .andExpect(jsonPath("$.data.firstLogin").doesNotHaveJsonPath());
        request(tenant, tenant.auditor()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.login.canManage").value(false))
                .andExpect(jsonPath("$.data.login.canRotateSecrets").value(false))
                .andExpect(jsonPath("$.data.directory.canManage").value(false))
                .andExpect(jsonPath("$.data.directory.canRotateSecrets").value(false))
                .andExpect(jsonPath("$.data.entitlements.canManage").value(false))
                .andExpect(jsonPath("$.data.firstLogin").doesNotHaveJsonPath());
    }

    @Test
    void pauseRevokesDormantSessionsAtomicallyAndPreservesHistoryAndIndependentSessions() throws Exception {
        Tenant tenant = tenant();
        enableRollouts(tenant);
        String connection = loginConnection(tenant);
        insertLoginSecret(tenant, connection);
        String revision = activateRevision(tenant, connection, 1);
        String dormant = recordSession(tenant, connection, revision, HISTORY, "1".repeat(64));
        String independent = recordSession(tenant, loginConnection(tenant), null, HISTORY, "2".repeat(64));
        transaction.executeWithoutResult(tx -> {
            connections.suspend(tenant.id(), connection, tenant.admin());
            assertThat(revoked(dormant)).isTrue();
            tx.setRollbackOnly();
        });
        assertThat(revoked(dormant)).isFalse();
        connections.suspend(tenant.id(), connection, tenant.admin());
        connections.resume(tenant.id(), connection, revision, tenant.admin());
        assertThat(revoked(dormant)).isTrue();
        assertThat(revoked(independent)).isFalse();
        var history = data(request(tenant, tenant.admin())).path("login").path("connections");
        assertThat(row(history, connection).path("lastSuccessfulLoginAt").asText()).isEqualTo(HISTORY.toString());
        String renewed = recordSession(tenant, connection, revision, HISTORY.plusSeconds(60), "3".repeat(64));
        assertThat(revoked(renewed)).isFalse();
        connections.disable(tenant.id(), connection, tenant.admin());
        assertThat(revoked(renewed)).isTrue();
        assertThat(revoked(independent)).isFalse();
    }

    private boolean revoked(String session) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT revoked_at IS NOT NULL FROM identity_session_origin WHERE id = ?", Boolean.class, session));
    }

    @Test
    void separatesTestedActiveRevisionFromTenantScopedSuccessfulSessionHistory() throws Exception {
        Tenant tenant = tenant();
        Tenant other = tenant();
        enableRollouts(tenant);
        String connection = loginConnection(tenant);
        insertLoginSecret(tenant, connection);
        String revision = activateRevision(tenant, connection, 1);
        String second = loginConnection(tenant);
        String foreign = loginConnection(other);
        recordSession(other, foreign, null, HISTORY.plusSeconds(500), "d".repeat(64));

        JsonNode login = data(request(tenant, tenant.admin())).path("login");
        JsonNode configured = row(login.path("connections"), connection);
        assertThat(login.path("shareableOrganizationSlug").asText()).isEqualTo(slug(tenant));
        assertThat(data(request(tenant, tenant.auditor())).path("login").has("shareableOrganizationSlug")).isFalse();
        assertThat(data(request(tenant, tenant.secrets())).path("login").has("shareableOrganizationSlug")).isFalse();
        assertThat(configured.path("publiclyAvailable").asBoolean()).isTrue();
        assertThat(configured.path("protocol").asText()).isEqualTo("OIDC");
        assertThat(configured.path("activeRevisionNumber").asLong()).isEqualTo(1);
        assertThat(configured.path("activeProbeStatus").asText()).isEqualTo("SUCCEEDED");
        assertThat(configured.has("activeRevisionLastSuccessfulLoginAt")).isFalse();
        assertThat(configured.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(configured.path("activeRevisionTested").asBoolean()).isTrue();
        assertThat(configured.has("lastSuccessfulLoginAt")).isFalse();

        String sessionId = recordSession(tenant, connection, null, HISTORY, SESSION_HASH);
        Instant attributed = HISTORY.minusSeconds(60);
        recordSession(tenant, connection, revision, attributed, "c".repeat(64));
        JsonNode authenticated = row(data(request(tenant, tenant.admin())).path("login").path("connections"), connection);
        assertThat(authenticated.path("activeRevisionLastSuccessfulLoginAt").asText()).isEqualTo(attributed.toString());
        String replacement = activateRevision(tenant, connection, 2);
        JsonNode revised = data(request(tenant, tenant.admin())).path("login").path("connections");
        assertThat(row(revised, connection).path("lastSuccessfulLoginAt").asText()).isEqualTo(HISTORY.toString());
        assertThat(row(revised, connection).path("activeRevisionTested").asBoolean()).isTrue();
        assertThat(row(revised, connection).has("activeRevisionLastSuccessfulLoginAt")).isFalse();
        assertThat(row(revised, connection).path("activeRevisionNumber").asLong()).isEqualTo(2);
        assertThat(row(revised, second).path("activeProbeStatus").asText()).isEqualTo("UNTESTED");
        assertThat(row(revised, second).has("lastSuccessfulLoginAt")).isFalse();
        assertThat(row(revised, second).path("activeRevisionTested").asBoolean()).isFalse();
        assertThat(revised.toString()).doesNotContain(foreign, revision, replacement, SUBJECT, SESSION_HASH, sessionId,
                tenant.admin(), ISSUER, KEY_ID, "publicHandle", "adapterKey", "sessionKey", "typedConfig", "ciphertext");

        probes.record(tenant.id(), connection, replacement, "fixture-request", HISTORY.plusSeconds(2),
                new ProbeOutcome("FAILED", "fixture-probe-failure", HISTORY.plusSeconds(3)));
        JsonNode failedProbe = row(data(request(tenant, tenant.admin())).path("login").path("connections"), connection);
        assertThat(failedProbe.path("activeRevisionTested").asBoolean()).isFalse();
        assertThat(failedProbe.path("activeProbeStatus").asText()).isEqualTo("FAILED");
        assertThat(failedProbe.path("lastSuccessfulLoginAt").asText()).isEqualTo(HISTORY.toString());
        assertThat(failedProbe.toString()).doesNotContain("fixture-probe-failure");

        jdbc.update("UPDATE login_connection SET status = 'SUSPENDED', active_revision_id = ? WHERE id = ?",
                revision, connection);
        jdbc.update("UPDATE identity_session_origin SET revoked_at = CURRENT_TIMESTAMP WHERE id = ?", sessionId);
        rollout.setOrganizationAllowlist(Set.of(other.id()));
        JsonNode paused = data(request(tenant, tenant.auditor())).path("login");
        assertThat(paused.path("available").asBoolean()).isFalse();
        assertThat(row(paused.path("connections"), connection).path("status").asText()).isEqualTo("SUSPENDED");
        assertThat(row(paused.path("connections"), connection).path("publiclyAvailable").asBoolean()).isFalse();
        assertThat(row(paused.path("connections"), connection).path("activeRevisionLastSuccessfulLoginAt").asText())
                .isEqualTo(attributed.toString());
        assertThat(row(paused.path("connections"), connection).path("lastSuccessfulLoginAt").asText())
                .isEqualTo(HISTORY.toString());
        rollout.setOrganizationAllowlist(Set.of(tenant.id()));
        jdbc.update("UPDATE login_connection SET status = 'ACTIVE' WHERE id = ?", connection);
        core.setMode(IdentityCoreMode.LEGACY);
        assertThat(data(request(tenant, tenant.admin())).path("login").path("available").asBoolean()).isFalse();
        assertThat(discovery.discover(slug(tenant), null, null).organizations()).isEmpty();
        oidc.setEnabled(false);
        assertThat(data(request(tenant, tenant.secrets())).path("login").path("canRotateSecrets").asBoolean()).isFalse();
    }

    @Test
    void reportsLdapOnlyCasOnlyAndMixedOrganizationsWithTheirOwnAdmissionRules() throws Exception {
        Tenant ldapOnly = tenant();
        Tenant casOnly = tenant();
        Tenant mixed = tenant();
        Tenant blocked = tenant();
        String ldapEndpoint = "ldaps://directory.example.test:636";
        String casEndpoint = "https://cas.example.test/app";
        ldap.setEnabled(true);
        ldap.setAllowedOrganizations(Set.of(slug(ldapOnly), slug(mixed)));
        ldap.setApprovedEndpoints(Map.of("directory", Set.of(ldapEndpoint)));
        cas.setEnabled(true);
        cas.setAllowedOrganizations(Set.of(slug(casOnly), slug(mixed)));
        cas.setApprovedEndpoints(Map.of("directory", Set.of(casEndpoint)));
        cas.setPublicBaseUrl("https://skillhub.example.test");
        rollout.setOrganizationAllowlist(Set.of(ldapOnly.id(), casOnly.id(), mixed.id(), blocked.id()));
        oidc.setEnabled(false);

        var ldapConfig = new LdapConnectionConfiguration("directory", ldapEndpoint, LdapDirectoryType.OPENLDAP,
                "dc=example,dc=test", "uid", "cn=reader,dc=example,dc=test");
        var casConfig = new CasConnectionConfiguration("directory", casEndpoint,
                CasConnectionConfiguration.Version.CAS_3_0, "employeeId");
        String ldapId = activeLdap(ldapOnly, ldapConfig);
        String casId = activeCas(casOnly, casConfig);
        String mixedLdap = activeLdap(mixed, ldapConfig);
        String mixedCas = activeCas(mixed, casConfig);
        String mixedOidc = loginConnection(mixed);
        insertLoginSecret(mixed, mixedOidc);
        activateRevision(mixed, mixedOidc, 1);
        String blockedCas = activeCas(blocked, casConfig);

        JsonNode ldapLogin = data(request(ldapOnly, ldapOnly.admin())).path("login");
        assertThat(ldapLogin.path("connections")).hasSize(1);
        assertThat(ldapLogin.path("available").asBoolean()).isTrue();
        assertThat(ldapLogin.path("canManage").asBoolean()).isTrue();
        assertThat(ldapLogin.path("shareableOrganizationSlug").asText()).isEqualTo(slug(ldapOnly));
        assertPublicConnection(ldapLogin, ldapId, "LDAP");

        JsonNode casLogin = data(request(casOnly, casOnly.admin())).path("login");
        assertThat(casLogin.path("connections")).hasSize(1);
        assertThat(casLogin.path("available").asBoolean()).isTrue();
        assertThat(casLogin.path("canManage").asBoolean()).isTrue();
        assertThat(casLogin.path("shareableOrganizationSlug").asText()).isEqualTo(slug(casOnly));
        assertPublicConnection(casLogin, casId, "CAS");
        assertDiscoveredProtocols(casOnly, "CAS");
        assertDiscoveredProtocols(ldapOnly, "LDAP");

        JsonNode all = data(request(mixed, mixed.admin())).path("login");
        assertThat(all.path("connections")).hasSize(3);
        assertPublicConnection(all, mixedLdap, "LDAP");
        assertPublicConnection(all, mixedCas, "CAS");
        assertPublicConnection(all, mixedOidc, "OIDC");
        assertDiscoveredProtocols(mixed, "OIDC", "LDAP", "CAS");
        request(mixed, blocked.admin()).andExpect(status().isForbidden());

        rollout.setOidcLoginEnabled(false);
        JsonNode denied = data(request(blocked, blocked.admin())).path("login");
        assertThat(denied.path("available").asBoolean()).isFalse();
        assertThat(denied.has("shareableOrganizationSlug")).isFalse();
        assertThat(row(denied.path("connections"), blockedCas).path("publiclyAvailable").asBoolean()).isFalse();
        cas.setApprovedEndpoints(Map.of());
        JsonNode noApproval = data(request(casOnly, casOnly.admin())).path("login");
        assertThat(noApproval.path("available").asBoolean()).isTrue();
        assertThat(noApproval.has("shareableOrganizationSlug")).isFalse();
        assertThat(row(noApproval.path("connections"), casId).path("publiclyAvailable").asBoolean()).isFalse();
        assertThat(discovery.discover(slug(casOnly), null, null).organizations()).isEmpty();

        rollout.setOrganizationAllowlist(Set.of(mixed.id()));
        JsonNode noCore = data(request(ldapOnly, ldapOnly.admin())).path("login");
        assertThat(noCore.path("available").asBoolean()).isFalse();
        assertThat(row(noCore.path("connections"), ldapId).path("publiclyAvailable").asBoolean()).isFalse();
        assertThat(noCore.has("shareableOrganizationSlug")).isFalse();
        assertThat(discovery.discover(slug(ldapOnly), null, null).organizations()).isEmpty();
    }

    private void assertDiscoveredProtocols(Tenant tenant, String... protocols) {
        assertThat(discovery.discover(slug(tenant), null, null).organizations()).singleElement().satisfies(org ->
                assertThat(org.loginOptions()).extracting(option -> option.protocol().name())
                        .containsExactlyInAnyOrder(protocols));
    }

    private static void assertPublicConnection(JsonNode login, String id, String protocol) {
        JsonNode connection = row(login.path("connections"), id);
        assertThat(connection.path("protocol").asText()).isEqualTo(protocol);
        assertThat(connection.path("activeRevisionNumber").asInt()).isEqualTo(1);
        assertThat(connection.path("activeProbeStatus").asText()).isEqualTo("SUCCEEDED");
        assertThat(connection.path("publiclyAvailable").asBoolean()).isTrue();
    }

    private String activeLdap(Tenant tenant, LdapConnectionConfiguration config) {
        return transaction.execute(ignored -> {
            var connection = LoginConnection.createOrganizationLdap(tenant.id(), "Company LDAP", tenant.admin(), HISTORY);
            var revision = LoginConnectionRevision.createLdap(connection.getId(), 1, config, 1L, tenant.admin(), HISTORY);
            return persistActiveConnection(tenant, connection, revision);
        });
    }

    private String activeCas(Tenant tenant, CasConnectionConfiguration config) {
        return transaction.execute(ignored -> {
            var connection = LoginConnection.createOrganizationCas(tenant.id(), "Company CAS", tenant.admin(), HISTORY);
            var revision = LoginConnectionRevision.createCas(connection.getId(), 1, config, tenant.admin(), HISTORY);
            return persistActiveConnection(tenant, connection, revision);
        });
    }

    private String persistActiveConnection(Tenant tenant, LoginConnection connection, LoginConnectionRevision revision) {
        entities.persist(connection);
        entities.flush();
        if (connection.isLdap()) {
            insertLoginSecret(tenant, connection.getId());
        }
        entities.persist(revision);
        entities.flush();
        probes.record(tenant.id(), connection.getId(), revision.getId(), "fixture-request", HISTORY,
                new ProbeOutcome("SUCCEEDED", null, HISTORY.plusSeconds(1)));
        connection.recordSuccessfulTest(revision.getId(), HISTORY);
        connection.activate(revision.getId(), HISTORY);
        return connection.getId();
    }

    private void insertLoginSecret(Tenant tenant, String connection) {
        jdbc.update("""
                INSERT INTO login_connection_secret_version (connection_id, binding_version, organization_id, purpose,
                    status, key_id, nonce, ciphertext, created_by)
                VALUES (?, 1, ?, 'fixture', 'AVAILABLE', ?, ?, ?, ?)
                """, connection, tenant.id(), KEY_ID, new byte[12], new byte[32], tenant.admin());
    }

    @Test
    void scopesDirectoryEvidenceAndShowsLatestFeishuRunWithoutLeakingSourcePayload() throws Exception {
        Tenant tenant = tenant();
        Tenant other = tenant();
        enableRollouts(tenant);
        String scim = source(tenant, false);
        String emptyScim = source(tenant, false);
        String feishu = source(tenant, true);
        String unconfiguredFeishu = source(tenant, true);
        String foreignScim = source(other, false);
        configureFeishu(tenant, feishu, APP_ID);
        directoryMember(tenant, scim + ":received", null);
        directoryMember(tenant, feishu + ":feishu-user", null);
        directoryMember(tenant, emptyScim, null);
        directoryMember(other, emptyScim + ":foreign-user", null);
        Instant current = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        feishuRun(tenant, feishu, "FAILED", current.minusSeconds(120), 0);
        feishuRun(tenant, feishu, "READY", current.minusSeconds(60), 0);

        JsonNode sources = data(request(tenant, tenant.admin())).path("directory").path("sources");
        assertThat(row(sources, scim).path("hasReceivedMembers").asBoolean()).isTrue();
        assertThat(row(sources, scim).has("latestRunAt")).isFalse();
        assertThat(row(sources, emptyScim).path("hasReceivedMembers").asBoolean()).isFalse();
        assertThat(row(sources, feishu).path("protocol").asText()).isEqualTo("FEISHU");
        assertThat(row(sources, feishu).has("hasReceivedMembers")).isFalse();
        assertThat(row(sources, feishu).path("latestRunStatus").asText()).isEqualTo("READY");
        assertThat(Instant.parse(row(sources, feishu).path("latestRunAt").asText())).isEqualTo(current.minusSeconds(60));
        assertThat(sources.toString()).doesNotContain(APP_ID, APP_SECRET, DIRECTORY_HASH, "fixture-token", "fixture-group",
                "provider detail", "secretHash", "tokenHint", "received", "foreign-user", foreignScim, unconfiguredFeishu);

        int index = 0;
        for (String runStatus : List.of("NO_CHANGES", "APPLIED", "FAILED")) {
            feishuRun(tenant, feishu, runStatus, current.plusSeconds(index++), 0);
            JsonNode result = data(request(tenant, tenant.auditor())).path("directory").path("sources");
            assertThat(row(result, feishu).path("latestRunStatus").asText()).isEqualTo(runStatus);
        }

        feishuRun(tenant, feishu, "READY", current.plusSeconds(index), 0);
        jdbc.update("UPDATE directory_reconciliation_source SET revision = 1 WHERE directory_connection_id = ?", feishu);
        assertThat(row(data(request(tenant, tenant.admin())).path("directory").path("sources"), feishu)
                .path("latestRunStatus").asText()).isEqualTo("FAILED");
        jdbc.update("UPDATE directory_connection SET status = 'SUSPENDED' WHERE id = ?", feishu);
        JsonNode paused = data(request(tenant, tenant.admin())).path("directory");
        assertThat(row(paused.path("sources"), feishu).path("status").asText()).isEqualTo("SUSPENDED");
        assertThat(row(paused.path("sources"), feishu).path("latestRunStatus").asText()).isEqualTo("FAILED");
    }

    @Test
    void splitsFirstLoginCountsAndKeepsWithdrawableClaimsWhenProvisioningIsOff() throws Exception {
        Tenant tenant = tenant();
        Tenant other = tenant();
        enableRollouts(tenant);
        String connection = loginConnection(tenant);
        String scim = source(tenant, false);
        String feishu = source(tenant, true);
        directoryMember(tenant, scim + ":eligible", null);
        String suspended = directoryMember(tenant, scim + ":suspended", null);
        String removed = directoryMember(tenant, scim + ":removed", null);
        String consumed = directoryMember(tenant, scim + ":consumed", newUser());
        String legacy = directoryMember(tenant, scim + ":legacy", null);
        directoryMember(tenant, feishu + ":excluded", null);
        directoryMember(other, scim + ":foreign", null);
        String withdraw = claim(tenant, connection, suspended, true, "ACTIVE");
        claim(tenant, connection, removed, true, "ACTIVE");
        claim(tenant, connection, consumed, true, "CONSUMED");
        claim(tenant, connection, legacy, false, "ACTIVE");
        jdbc.update("UPDATE organization_membership SET status = 'SUSPENDED' WHERE id = ?", suspended);
        jdbc.update("UPDATE organization_membership SET status = 'DEPROVISIONED' WHERE id = ?", removed);

        request(tenant, tenant.admin()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.firstLogin.eligibleCount").value(1))
                .andExpect(jsonPath("$.data.firstLogin.pendingCount").value(2));
        JsonNode counts = data(request(tenant, tenant.admin())).path("firstLogin");
        assertThat(counts.toString()).doesNotContain(SUBJECT, suspended, removed, consumed, withdraw, "membershipId");
        request(tenant, tenant.secrets()).andExpect(status().isOk()).andExpect(jsonPath("$.data.firstLogin").doesNotHaveJsonPath());

        directory.setEnabled(false);
        request(tenant, tenant.admin()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.directory.scimEnabled").value(false))
                .andExpect(jsonPath("$.data.firstLogin.registrationEnabled").value(false))
                .andExpect(jsonPath("$.data.firstLogin.eligibleCount").value(0))
                .andExpect(jsonPath("$.data.firstLogin.pendingCount").value(2));
        mvc.perform(delete("/api/v1/organizations/" + tenant.id() + "/oidc-preauthorizations/" + withdraw)
                        .with(authentication(auth(tenant.admin(), Set.of()))).with(csrf()))
                .andExpect(status().isOk());
        request(tenant, tenant.admin()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.firstLogin.pendingCount").value(1));
    }

    @Test
    void preservesLatestMappingHistoryAndChecksOrganizationTargetAndSourceAuthority() throws Exception {
        Tenant tenant = tenant();
        Tenant other = tenant();
        enableRollouts(tenant);
        long target = namespace(tenant, NamespaceRole.ADMIN);
        long ownerOnly = namespace(tenant, null);
        long foreignTarget = namespace(other, NamespaceRole.OWNER);
        String source = source(tenant, false);
        String feishuSource = source(tenant, true);
        configureFeishu(tenant, feishuSource, "cli_old_app");
        String applied = mapping(tenant, source, target, "MEMBER", "ACTIVE");
        String noTargetAuthority = mapping(tenant, source, ownerOnly, "MEMBER", "ACTIVE");
        String elevated = mapping(tenant, source, target, "OWNER", "ACTIVE");
        String wrongApp = mapping(tenant, feishuSource, target, "MEMBER", "ACTIVE");
        String archived = mapping(tenant, source, target, "MEMBER", "ACTIVE");
        String foreign = mapping(other, source(other, false), foreignTarget, "MEMBER", "ACTIVE");
        Instant start = clock.instant().truncatedTo(ChronoUnit.SECONDS).minusSeconds(120);
        mappingRun(tenant, applied, "APPLIED", start, start.plusSeconds(30), null);
        Instant previewAt = start.plusSeconds(60);
        mappingRun(tenant, applied, "PREVIEWED", previewAt, null, previewAt.plus(15, ChronoUnit.MINUTES));
        mappingRun(tenant, archived, "APPLIED", start, start.plusSeconds(15), null);
        jdbc.update("""
                UPDATE organization_namespace_entitlement_mapping SET status = 'ARCHIVED', revision = revision + 1
                WHERE id = ?
                """, archived);

        JsonNode entitlements = data(request(tenant, tenant.admin())).path("entitlements");
        assertThat(entitlements.path("canManage").asBoolean()).isTrue();
        JsonNode rows = entitlements.path("mappings");
        JsonNode preview = row(rows, applied);
        assertThat(preview.path("latestRunStatus").asText()).isEqualTo("PREVIEWED");
        assertThat(preview.path("lastAppliedAt").asText()).isEqualTo(start.plusSeconds(30).toString());
        assertThat(preview.path("manageable").asBoolean()).isTrue();
        assertThat(preview.path("groupDisplayName").asText()).isEqualTo("Engineering Directory");
        assertThat(preview.path("namespaceDisplayName").asText()).isEqualTo("Team Namespace");
        assertThat(row(rows, noTargetAuthority).path("manageable").asBoolean()).isFalse();
        assertThat(row(rows, elevated).path("manageable").asBoolean()).isFalse();
        assertThat(row(rows, wrongApp).path("manageable").asBoolean()).isFalse();
        assertThat(row(rows, archived).path("status").asText()).isEqualTo("ARCHIVED");
        assertThat(row(rows, archived).path("latestRunStatus").asText()).isEqualTo("APPLIED");
        assertThat(row(rows, archived).path("lastAppliedAt").asText()).isEqualTo(start.plusSeconds(15).toString());
        assertThat(rows.toString()).doesNotContain(foreign, "provider detail", "externalGroupId", "changes", "namespaceRole");
        assertThat(row(data(request(tenant, tenant.owner())).path("entitlements").path("mappings"), elevated)
                .path("manageable").asBoolean()).isTrue();
        assertThat(row(data(request(tenant, tenant.auditor())).path("entitlements").path("mappings"), applied)
                .path("manageable").asBoolean()).isFalse();

        jdbc.update("""
                UPDATE organization_namespace_entitlement_run SET expires_at = CURRENT_TIMESTAMP
                WHERE mapping_id = ? AND status = 'PREVIEWED'
                """, applied);
        JsonNode expired = row(data(request(tenant, tenant.admin())).path("entitlements").path("mappings"), applied);
        assertThat(expired.path("latestRunStatus").asText()).isEqualTo("PENDING_APPLY");
        assertThat(expired.path("lastAppliedAt").asText()).isEqualTo(start.plusSeconds(30).toString());

        mappingRun(tenant, applied, "NO_CHANGES", start.plusSeconds(90), start.plusSeconds(90), null);
        JsonNode noChanges = row(data(request(tenant, tenant.admin())).path("entitlements").path("mappings"), applied);
        assertThat(noChanges.path("latestRunStatus").asText()).isEqualTo("NO_CHANGES");
        assertThat(noChanges.path("lastAppliedAt").asText()).isEqualTo(start.plusSeconds(30).toString());
        mappingRun(tenant, applied, "CONFLICT", start.plusSeconds(120), null, null);
        directory.setGroupsEnabled(false);
        JsonNode conflict = row(data(request(tenant, tenant.admin())).path("entitlements").path("mappings"), applied);
        assertThat(conflict.path("latestRunStatus").asText()).isEqualTo("CONFLICT");
        assertThat(conflict.path("lastAppliedAt").asText()).isEqualTo(start.plusSeconds(30).toString());
        assertThat(conflict.path("manageable").asBoolean()).isFalse();
    }

    @Test
    void changedMappingRoleNeedsApplicationAndRetainsLastSuccessfulApply() throws Exception {
        Tenant tenant = tenant();
        enableRollouts(tenant);
        long target = namespace(tenant, NamespaceRole.ADMIN);
        String mapping = mapping(tenant, source(tenant, false), target, "MEMBER", "ACTIVE");
        mappingRun(tenant, mapping, "APPLIED", HISTORY.minusSeconds(30), HISTORY, null);
        JsonNode applied = row(data(request(tenant, tenant.owner())).path("entitlements").path("mappings"), mapping);
        assertThat(applied.path("latestRunStatus").asText()).isEqualTo("APPLIED");

        mvc.perform(put("/api/v1/organizations/{org}/namespace-entitlements/{mapping}", tenant.id(), mapping)
                        .with(authentication(auth(tenant.owner(), Set.of()))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsBytes(Map.of("namespaceId", target, "namespaceRole", "ADMIN"))))
                .andExpect(status().isOk());

        JsonNode edited = row(data(request(tenant, tenant.owner())).path("entitlements").path("mappings"), mapping);
        assertThat(edited.path("latestRunStatus").asText()).isEqualTo("PENDING_APPLY");
        assertThat(edited.path("lastAppliedAt").asText()).isEqualTo(HISTORY.toString());
    }

    @Test
    void isolatesARealDatabaseReadFailureAndCanRetryThatSection() throws Exception {
        Tenant tenant = tenant();
        enableRollouts(tenant);
        String scim = source(tenant, false);
        doAnswer(invocation -> jdbc.queryForObject("SELECT CAST('fixture database read failure' AS bigint)", Long.class))
                .doCallRealMethod().when(overviewQueries).directorySources(eq(tenant.id()), eq(true), eq(APP_ID),
                        any(Instant.class));

        JsonNode failed = data(request(tenant, tenant.admin()));
        assertThat(failed.path("directory").toString()).isEqualTo("{\"unavailable\":true}");
        assertThat(failed.path("login").path("connections").isArray()).isTrue();
        assertThat(failed.path("firstLogin").path("pendingCount").asInt()).isZero();
        assertThat(failed.path("entitlements").path("mappings").isArray()).isTrue();
        JsonNode retried = data(request(tenant, tenant.admin())).path("directory");
        assertThat(retried.path("unavailable").asBoolean()).isFalse();
        assertThat(row(retried.path("sources"), scim).path("hasReceivedMembers").asBoolean()).isFalse();
    }

    @Test
    void unavailableLoginProjectionLeavesOtherSectionsReadable() throws Exception {
        Tenant tenant = tenant();
        enableRollouts(tenant);
        doAnswer(invocation -> jdbc.queryForObject("SELECT CAST('fixture probe read failure' AS bigint)", Long.class))
                .doCallRealMethod().when(overviewQueries).loginConnections(tenant.id());

        JsonNode failed = data(request(tenant, tenant.admin()));
        assertThat(failed.path("login").toString()).isEqualTo("{\"unavailable\":true}");
        assertThat(failed.path("directory").path("sources").isArray()).isTrue();
        assertThat(failed.path("firstLogin").path("pendingCount").asInt()).isZero();
        assertThat(failed.path("entitlements").path("mappings").isArray()).isTrue();
        assertThat(data(request(tenant, tenant.admin())).path("login").path("unavailable").asBoolean()).isFalse();
    }

    @Test
    void readsSameNumberOfSummaryStatementsAsDirectoryMembersAndMappingsGrow() throws Exception {
        Tenant tenant = tenant();
        enableRollouts(tenant);
        long target = namespace(tenant, NamespaceRole.ADMIN);
        String scim = source(tenant, false);
        clearInvocations(jdbc, namedJdbc);
        JsonNode empty = data(request(tenant, tenant.admin()));
        long before = summaryStatements();
        assertThat(empty.path("firstLogin").path("eligibleCount").asInt()).isZero();
        assertThat(empty.path("entitlements").path("mappings")).isEmpty();

        for (int i = 0; i < 12; i++) {
            directoryMember(tenant, scim + ":employee-" + i, null);
            mapping(tenant, scim, target, "MEMBER", "ACTIVE");
        }
        source(tenant, false);
        source(tenant, false);
        loginConnection(tenant);
        loginConnection(tenant);
        clearInvocations(jdbc, namedJdbc);
        JsonNode populated = data(request(tenant, tenant.admin()));
        assertThat(populated.path("firstLogin").path("eligibleCount").asInt()).isEqualTo(12);
        assertThat(populated.path("entitlements").path("mappings")).hasSize(12);
        assertThat(before).isEqualTo(6);
        assertThat(summaryStatements()).isEqualTo(before);
    }

    private long summaryStatements() {
        long projections = mockingDetails(namedJdbc).getInvocations().stream()
                .filter(invocation -> invocation.getMethod().getName().equals("query")
                        || invocation.getMethod().getName().equals("queryForObject"))
                // Map and Class overloads delegate to these SqlParameterSource overloads.
                .filter(invocation -> invocation.getArguments().length == 3
                        && invocation.getArgument(1) instanceof SqlParameterSource
                        && invocation.getArgument(0) instanceof String sql
                        && (sql.contains("last_applied_at") || sql.contains("identity_session_origin")
                        || sql.contains("FROM organization_domain")
                        || sql.contains("has_received_members") || sql.contains("SELECT EXISTS (SELECT 1 FROM namespace")))
                .count();
        long counts = mockingDetails(jdbc).getInvocations().stream()
                .filter(invocation -> invocation.getMethod().getName().equals("queryForObject"))
                .filter(invocation -> invocation.getArgument(0) instanceof String sql
                        && sql.contains("COUNT(*) FILTER (WHERE c.first_login_only)"))
                .count();
        return projections + counts;
    }

    private void enableRollouts(Tenant tenant) {
        rollout.setOrganizationAllowlist(Set.of(tenant.id()));
        directory.setEnabled(true);
        directory.setGroupsEnabled(true);
        directory.setOrganizationAllowlist(Set.of(tenant.id()));
        feishu.setEnabled(true);
        feishu.setAppId(APP_ID);
        feishu.setAppSecret(APP_SECRET);
        feishu.setOrganizationId(tenant.id());
    }

    private Tenant tenant() {
        return transaction.execute(ignored -> {
            String owner = persistUser();
            String admin = persistUser();
            String secrets = persistUser();
            String auditor = persistUser();
            entities.flush();
            Instant now = clock.instant();
            Organization org = Organization.create("overview-" + id(), "Overview Company", owner, now);
            entities.persist(org);
            entities.flush();
            for (String actor : List.of(owner, admin, secrets, auditor)) {
                var member = OrganizationMembership.provisioned(org.getId(), MembershipSourceType.MANUAL,
                        "manual-" + actor, "Fixture actor", null, now);
                member.activate(actor, now);
                entities.persist(member);
            }
            entities.flush();
            entities.persist(OrganizationRoleBinding.grant(org.getId(), owner, OrganizationRole.ORG_OWNER, owner, now));
            entities.persist(OrganizationRoleBinding.grant(org.getId(), admin, OrganizationRole.IDENTITY_ADMIN, owner, now));
            entities.persist(OrganizationRoleBinding.grant(org.getId(), secrets, OrganizationRole.LOGIN_SECRET_ADMIN, owner, now));
            entities.persist(OrganizationRoleBinding.grant(org.getId(), auditor, OrganizationRole.ORG_AUDITOR, owner, now));
            return new Tenant(org.getId(), owner, admin, secrets, auditor);
        });
    }

    private String newUser() {
        return transaction.execute(ignored -> persistUser());
    }

    private String persistUser() {
        String actor = "actor-" + id();
        entities.persist(new UserAccount(actor, actor, actor + "@example.test", ""));
        return actor;
    }

    private String loginConnection(Tenant tenant) {
        return transaction.execute(ignored -> {
            var connection = LoginConnection.createOrganization(tenant.id(), "Company login", tenant.admin(), clock.instant());
            entities.persist(connection);
            return connection.getId();
        });
    }

    private String activateRevision(Tenant tenant, String connection, long version) {
        return transaction.execute(ignored -> {
            var revision = LoginConnectionRevision.create(connection, version,
                    new OidcConnectionConfiguration(ISSUER, "fixture-client"), 1L, tenant.admin(), HISTORY);
            entities.persist(revision);
            entities.flush();
            probes.record(tenant.id(), connection, revision.getId(), "fixture-request", HISTORY,
                    new ProbeOutcome("SUCCEEDED", null, HISTORY.plusSeconds(1)));
            var current = entities.find(LoginConnection.class, connection);
            current.recordSuccessfulTest(revision.getId(), HISTORY);
            current.activate(revision.getId(), HISTORY);
            return revision.getId();
        });
    }

    private String recordSession(Tenant tenant, String connection, String revision, Instant authenticatedAt, String hash) {
        String identity = id();
        String session = id();
        jdbc.update("""
                INSERT INTO external_identity (id, organization_id, connection_id, issuer, subject_type, subject_value, user_id)
                VALUES (?, ?, ?, ?, 'oidc', ?, ?)
                """, identity, tenant.id(), connection, ISSUER, SUBJECT + identity, tenant.admin());
        jdbc.update("""
                INSERT INTO identity_session_origin (id, session_key_hash, user_id, organization_id, membership_id,
                    login_connection_id, external_identity_id, authenticated_at, assurance, organization_authority_version,
                    membership_authority_version, login_connection_revision_id)
                SELECT ?, ?, user_id, organization_id, id, ?, ?, ?, 'fixture', 0, 0, ?
                FROM organization_membership WHERE organization_id = ? AND user_id = ?
                """, session, hash, connection, identity, Timestamp.from(authenticatedAt), revision, tenant.id(), tenant.admin());
        return session;
    }

    private String slug(Tenant tenant) {
        return jdbc.queryForObject("SELECT slug FROM organization WHERE id = ?", String.class, tenant.id());
    }

    private String source(Tenant tenant, boolean isFeishu) {
        return transaction.execute(ignored -> {
            Instant now = clock.instant();
            var connection = isFeishu ? DirectoryConnection.createFeishu(tenant.id(), tenant.admin(), now)
                    : DirectoryConnection.create(tenant.id(), tenant.admin(), DIRECTORY_HASH, "fixture-token", now);
            connection.activate(now);
            entities.persist(connection);
            return connection.getId();
        });
    }

    private void configureFeishu(Tenant tenant, String source, String appId) {
        jdbc.update("""
                INSERT INTO directory_reconciliation_source (organization_id, directory_connection_id, app_id, group_id)
                VALUES (?, ?, ?, 'fixture-group')
                """, tenant.id(), source, appId);
    }

    private void feishuRun(Tenant tenant, String source, String status, Instant createdAt, long sourceRevision) {
        jdbc.update("""
                INSERT INTO directory_reconciliation_run (organization_id, directory_connection_id, id, status,
                    authority_version, source_revision, created_at, payload)
                SELECT organization_id, id, ?, ?, authority_version, ?, ?, '{"error":"provider detail"}'::jsonb
                FROM directory_connection WHERE organization_id = ? AND id = ?
                """, id(), status, sourceRevision, Timestamp.from(createdAt), tenant.id(), source);
    }

    private String directoryMember(Tenant tenant, String sourceId, String actor) {
        return transaction.execute(ignored -> {
            Instant now = clock.instant();
            var member = OrganizationMembership.directoryProvisioned(tenant.id(), sourceId, "fixture-user",
                    "Fixture employee", null, null, null, now);
            if (actor != null) {
                member.activate(actor, now);
            }
            entities.persist(member);
            return member.getId();
        });
    }

    private String claim(Tenant tenant, String connection, String member, boolean firstLoginOnly, String status) {
        String id = id();
        jdbc.update("""
                INSERT INTO preprovisioned_login_subject (id, organization_id, membership_id, login_connection_id,
                    issuer, subject_type, subject_value, first_login_only, status)
                VALUES (?, ?, ?, ?, ?, 'oidc', ?, ?, ?)
                """, id, tenant.id(), member, connection, ISSUER, SUBJECT + id, firstLoginOnly, status);
        return id;
    }

    private long namespace(Tenant tenant, NamespaceRole adminRole) {
        return transaction.execute(ignored -> {
            var space = new Namespace("team-" + id(), "Team Namespace", tenant.owner());
            entities.persist(space);
            entities.flush();
            entities.persist(new NamespaceMember(space.getId(), tenant.owner(), NamespaceRole.OWNER));
            if (adminRole != null) {
                entities.persist(new NamespaceMember(space.getId(), tenant.admin(), adminRole));
            }
            return space.getId();
        });
    }

    private String mapping(Tenant tenant, String source, long target, String role, String status) {
        String group = id();
        jdbc.update("""
                INSERT INTO directory_group (id, organization_id, directory_connection_id, external_id, display_name, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'Engineering Directory', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id(), tenant.id(), source, group);
        String mapping = id();
        jdbc.update("""
                INSERT INTO organization_namespace_entitlement_mapping (id, organization_id, directory_connection_id,
                    external_group_id, namespace_id, namespace_role, status, created_by, updated_by, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, mapping, tenant.id(), source, group, target, role, status, tenant.owner(), tenant.owner());
        return mapping;
    }

    private void mappingRun(Tenant tenant, String mapping, String status, Instant created, Instant applied, Instant expires) {
        jdbc.update("""
                INSERT INTO organization_namespace_entitlement_run (id, organization_id, mapping_id, status, mapping_revision,
                    source_revision, namespace_revision, changes, created_by, created_at, applied_at, expires_at)
                SELECT ?, organization_id, id, ?, revision, 'fixture-revision', 0, '[]'::jsonb, ?, ?, ?, ?
                FROM organization_namespace_entitlement_mapping WHERE organization_id = ? AND id = ?
                """, id(), status, tenant.owner(), Timestamp.from(created), applied == null ? null : Timestamp.from(applied),
                expires == null ? null : Timestamp.from(expires), tenant.id(), mapping);
    }

    private ResultActions request(Tenant tenant, String actor) throws Exception {
        return request(tenant, actor, Set.of());
    }

    private ResultActions request(Tenant tenant, String actor, Set<String> roles) throws Exception {
        return mvc.perform(get(tenant.path()).with(authentication(auth(actor, roles))));
    }

    private JsonNode data(ResultActions response) throws Exception {
        return mapper.readTree(response.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray())
                .path("data");
    }

    private static JsonNode row(JsonNode rows, String id) {
        for (JsonNode row : rows) {
            if (id.equals(row.path("id").asText())) {
                return row;
            }
        }
        throw new AssertionError("Missing authorized summary row " + id);
    }

    private static UsernamePasswordAuthenticationToken auth(String actor, Set<String> roles) {
        var principal = new PlatformPrincipal(actor, actor, actor + "@example.test", "", "github", roles);
        return new UsernamePasswordAuthenticationToken(principal, null, List.of());
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private record Tenant(String id, String owner, String admin, String secrets, String auditor) {
        private String path() {
            return "/api/v1/organizations/" + id + "/onboarding-overview";
        }
    }
}
