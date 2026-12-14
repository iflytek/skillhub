package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.TestRedisConfig;
import com.iflytek.skillhub.auth.connection.ldap.LdapAccessProperties;
import com.iflytek.skillhub.auth.connection.ldap.LdapConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryClient;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryIdentity;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryType;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretService;
import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationException;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationFailure;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationService;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.IdentityAssertion;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.auth.identity.IdentityBindingService;
import com.iflytek.skillhub.auth.local.LocalAuthService;
import com.iflytek.skillhub.auth.oauth.OAuthClaims;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.auth.session.IdentitySessionOriginGuard;
import com.iflytek.skillhub.auth.settings.LocalAuthSettingsService;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.domain.user.UserStatus;
import com.iflytek.skillhub.dto.LdapRegistrationResponse.Status;
import com.iflytek.skillhub.search.SearchRebuildService;
import com.iflytek.skillhub.storage.ObjectStorageService;
import com.iflytek.skillhub.support.PostgresTestImage;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {
        "skillhub.builtin-skills.enabled=false",
        "skillhub.bootstrap.admin.enabled=false",
        "skillhub.namespace.personal-provisioning.enabled=false",
        "skillhub.namespace.enrollment.enabled=true",
        "skillhub.enterprise.oidc.enabled=true",
        "skillhub.enterprise.oidc-login-enabled=true",
        "logging.level.com.iflytek.skillhub.service.NamespaceEnrollmentAutomaticProcessor=WARN",
        "skillhub.enterprise.oidc-callback-base-uri=https://registry.example.test",
        "skillhub.enterprise.secret-envelope.active-key-id=fixture",
        "skillhub.identity.core.mode=ACTIVE"
})
@ActiveProfiles("test")
@Import(TestRedisConfig.class)
@Testcontainers
class NamespaceEnrollmentEventsPostgresTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("skillhub.enterprise.secret-envelope.keys",
                () -> "fixture:" + Base64.getEncoder().encodeToString(new byte[32]));
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;
    @Autowired private LocalAuthService localAuth;
    @Autowired private IdentityBindingService publicAuth;
    @Autowired private AdminUserAppService adminUsers;
    @Autowired private NamespaceAccessService access;
    @Autowired private NamespaceEnrollmentGate gate;
    @Autowired private NamespaceEnrollmentAutomaticProcessor automatic;
    @Autowired private EnterpriseIdentityAssociationService associations;
    @Autowired private EnterpriseIdentityRolloutProperties rollout;
    @Autowired private LdapAccessProperties ldapAccess;
    @Autowired private LoginConnectionSecretService secrets;
    @Autowired private LoginConnectionRevisionRepository revisions;
    @Autowired private EnterpriseLdapConnectionService ldapConnections;
    @Autowired private EnterpriseLdapAuthService ldapAuth;
    @Autowired private LdapRegistrationService registrations;
    @Autowired private LdapBindingManagementService bindings;
    @Autowired private IdentitySessionOriginGuard sessionGuard;
    @MockitoBean private LdapDirectoryClient directory;
    @MockitoBean private LocalAuthSettingsService localSettings;
    @MockitoBean private ObjectStorageService storage;
    @MockitoBean private SearchRebuildService searchRebuild;

    private final List<Long> policies = new ArrayList<>();
    private final Set<Long> blockedNamespaces = new HashSet<>();
    private final String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);

    @AfterEach
    void closePolicies() {
        for (long namespaceId : blockedNamespaces) {
            jdbc.execute("ALTER TABLE namespace_enrollment_grant DROP CONSTRAINT fail_grant_" + namespaceId);
        }
        for (long id : policies) {
            jdbc.update("UPDATE namespace_enrollment_policy SET status = 'ARCHIVED' WHERE id = ?", id);
        }
        gate.synchronizeConfiguration();
    }

    @Test
    void registersLocalAndPublicAccountsAndMatchesOnlyTheExactVerifiedPublicSource() {
        Target all = teamPolicy("all", "ALL_ACCOUNTS", null, null);
        Target github = teamPolicy("github", "EXTERNAL_SOURCES", null, "public:github");
        Target other = teamPolicy("other", "EXTERNAL_SOURCES", null, "public:other");

        String local = registerLocal();
        assertThat(facts(local)).singleElement().satisfies(fact -> assertThat(fact)
                .containsEntry("kind", "ACTIVATION").containsEntry("source_key", null));
        assertThat(workStates(local)).containsOnlyKeys(all.namespaceId());
        assertGrant(local, all);

        OAuthClaims claims = claims("exact");
        String external = publicAuth.bindOrCreate(claims, UserStatus.ACTIVE).userId();
        assertThat(publicAuth.bindOrCreate(claims, UserStatus.ACTIVE).userId()).isEqualTo(external);
        assertThat(facts(external)).singleElement().satisfies(fact -> assertThat(fact)
                .containsEntry("kind", "ACTIVATION").containsEntry("source_key", "public:github"));
        assertThat(workStates(external)).containsOnlyKeys(all.namespaceId(), github.namespaceId());
        automatic.recover();
        assertGrant(external, github);
        assertThat(access.findRole(other.namespaceId(), external)).isEmpty();
    }

    @Test
    void approvesPendingWithItsSavedSourceAndTreatsLegacyUnknownSourceAsAccountOnly() {
        Target all = teamPolicy("all", "ALL_ACCOUNTS", null, null);
        Target github = teamPolicy("github", "EXTERNAL_SOURCES", null, "public:github");
        OAuthClaims claims = claims("pending");
        publicAuth.createPendingUserIfAbsent(claims);
        String pending = jdbc.queryForObject("SELECT user_id FROM identity_binding WHERE subject = ?", String.class,
                claims.subject());
        assertThat(facts(pending)).isEmpty();
        adminUsers.updateUserStatus(pending, "DISABLED");
        adminUsers.updateUserStatus(pending, "ACTIVE");
        automatic.recover();
        assertGrant(pending, github);
        adminUsers.updateUserStatus(pending, "DISABLED");
        adminUsers.updateUserStatus(pending, "ACTIVE");
        assertThat(facts(pending)).singleElement().satisfies(fact -> assertThat(fact)
                .containsEntry("source_key", "public:github"));
        assertThat(access.findRole(github.namespaceId(), pending)).contains(NamespaceRole.MEMBER);

        String legacy = "legacy-" + suffix;
        jdbc.update("INSERT INTO user_account(id, display_name, status) VALUES (?, ?, 'PENDING')", legacy, legacy);
        jdbc.update("INSERT INTO identity_binding(user_id, provider_code, subject) VALUES (?, 'github', ?)", legacy, legacy);
        adminUsers.updateUserStatus(legacy, "ACTIVE");
        assertThat(facts(legacy)).singleElement().satisfies(fact -> assertThat(fact).containsEntry("source_key", null));
        assertThat(workStates(legacy)).containsOnlyKeys(all.namespaceId());
        assertGrant(legacy, all);
        assertThat(access.findRole(github.namespaceId(), legacy)).isEmpty();
    }

    @Test
    void rolledBackActivationLeavesNoFactOrWorkAndOffIntervalFactsDoNotReplay() {
        Target all = teamPolicy("all", "ALL_ACCOUNTS", null, null);
        jdbc.update("UPDATE namespace_enrollment_gate SET enabled = FALSE, changed_at = clock_timestamp() WHERE id = 1");
        String existing = registerLocal();
        assertThat(facts(existing)).singleElement().satisfies(fact -> assertThat(fact)
                .containsEntry("automatic_eligible", false));
        gate.synchronizeConfiguration();
        adminUsers.updateUserStatus(existing, "DISABLED");
        adminUsers.updateUserStatus(existing, "ACTIVE");
        assertThat(workStates(existing)).isEmpty();
        assertThat(access.findRole(all.namespaceId(), existing)).isEmpty();

        var rolledBack = new String[1];
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
            rolledBack[0] = localAuth.register("rollback_" + suffix, "Example123!",
                    "rollback-" + suffix + "@example.test").userId();
            assertThat(workStates(rolledBack[0])).containsEntry(all.namespaceId(), "PENDING");
            throw new IllegalStateException("rollback fixture");
        })).hasMessage("rollback fixture");
        assertThat(facts(rolledBack[0])).isEmpty();
        assertThat(workStates(rolledBack[0])).isEmpty();
        assertThat(access.findRole(all.namespaceId(), rolledBack[0])).isEmpty();
    }

    @Test
    void recoversOneFailedTargetWithoutDuplicatingSuccessfulGrantOrAudit() {
        Target ordinary = teamPolicy("ordinary", "ALL_ACCOUNTS", null, null);
        Target damaged = teamPolicy("damaged", "ALL_ACCOUNTS", null, null);
        blockGrant(damaged);

        String user = registerLocal();
        automatic.recover();
        assertGrant(user, ordinary);
        awaitAttempts(user, damaged, 1);
        assertThat(access.findRole(damaged.namespaceId(), user)).isEmpty();
        for (int expected = 2; expected <= 5; expected++) {
            makeDue(damaged);
            automatic.recover();
            awaitAttempts(user, damaged, expected);
        }
        assertThat(workStates(user)).containsEntry(damaged.namespaceId(), "FAILED");
        long workId = jdbc.queryForObject("""
                SELECT w.id FROM namespace_enrollment_work w
                JOIN namespace_enrollment_fact f ON f.id = w.fact_id
                WHERE f.user_id = ? AND w.namespace_id = ?
                """, Long.class, user, damaged.namespaceId());
        unblockGrant(damaged);
        boolean queued = transactions.execute(status -> automatic.retryFailed(damaged.policyId(), workId));
        assertThat(queued).isTrue();
        makeDue(damaged);
        automatic.recover();
        automatic.recover();
        assertGrant(user, damaged);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_log WHERE action = 'NAMESPACE_ENROLLMENT_GRANTED' AND target_ref = ?
                """, Long.class, user)).isEqualTo(2L);
    }

    @Test
    void reopeningTheDeploymentSwitchCannotRedeemWorkFromTheOldInterval() {
        Target team = teamPolicy("old-interval", "ALL_ACCOUNTS", null, null);
        blockGrant(team);
        String user = registerLocal();
        awaitAttempts(user, team, 1);
        var firstInterval = gate.enabledSince().orElseThrow();
        gate.synchronizeConfiguration();
        assertThat(gate.enabledSince()).contains(firstInterval);

        jdbc.update("UPDATE namespace_enrollment_gate SET enabled = FALSE, changed_at = clock_timestamp() WHERE id = 1");
        makeDue(team);
        automatic.recover();
        assertThat(workStates(user)).containsEntry(team.namespaceId(), "PENDING");
        gate.synchronizeConfiguration();
        automatic.recover();
        assertThat(workStates(user)).containsEntry(team.namespaceId(), "STALE_POLICY");
        assertThat(access.findRole(team.namespaceId(), user)).isEmpty();
    }

    @Test
    void existingAccountsFirstVerifiedEnterpriseLinkCannotRedeemWorkAfterIssuerReplacement() {
        String user = registerLocal();
        String organization = "org-" + suffix;
        String membership = "member-" + suffix;
        String connection = "connection-" + suffix;
        String issuer = "https://login.original.example";
        jdbc.update("INSERT INTO organization (id, slug, display_name, created_by) VALUES (?, ?, ?, ?)",
                organization, organization, organization, user);
        jdbc.update("""
                INSERT INTO organization_membership (id, organization_id, user_id, status, source_type)
                VALUES (?, ?, ?, 'ACTIVE', 'MANUAL')
                """, membership, organization, user);
        jdbc.update("""
                INSERT INTO login_connection(id, public_handle, scope_type, organization_id, display_name, adapter_key)
                VALUES (?, ?, 'ORGANIZATION', ?, 'Test OIDC', 'oidc-standard')
                """, connection, connection, organization);
        replaceIssuer(connection, issuer, 1);
        Set<String> previous = Set.copyOf(rollout.getOrganizationAllowlist());
        rollout.setOrganizationAllowlist(Set.of(organization));
        Target team = teamPolicy("organization", "ORGANIZATION", organization, null);
        blockGrant(team);
        try {
            var assertion = new IdentityAssertion(Optional.of(organization), connection, URI.create(issuer),
                    new SubjectRef(SubjectType.OIDC, suffix), Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.empty(), Set.of(), Instant.now(), Map.of());
            associations.linkVerifiedActor(assertion, user, membership, 0, Instant.now().plusSeconds(30), () -> {});
            assertThat(facts(user)).satisfiesExactly(
                    fact -> assertThat(fact).containsEntry("kind", "ACTIVATION").containsEntry("source_key", null),
                    fact -> assertThat(fact).containsEntry("kind", "ORGANIZATION_BINDING")
                            .containsEntry("source_key", "enterprise:" + connection));
            assertThat(workStates(user)).containsEntry(team.namespaceId(), "PENDING");
            awaitAttempts(user, team, 1);
            unblockGrant(team);
            replaceIssuer(connection, "https://login.replacement.example", 2);
            makeDue(team);
            automatic.recover();
            assertThat(workStates(user)).containsEntry(team.namespaceId(), "INELIGIBLE");
            assertThat(access.findRole(team.namespaceId(), user)).isEmpty();
        } finally {
            rollout.setOrganizationAllowlist(previous);
        }
    }

    @Test
    void authentikClaimsAndSelfLinksRemainScopedAndNeverGrantOrganizationEnrollment() throws Exception {
        String admin = registerLocal();
        String organization = "org-" + suffix;
        String other = "other-" + suffix;
        String connection = "ldap-" + suffix;
        String second = "second-" + suffix;
        String foreign = "foreign-" + suffix;
        var config = new LdapConnectionConfiguration("work", "ldaps://directory.example.test",
                LdapDirectoryType.AUTHENTIK, "ou=users,dc=example,dc=test", "cn", "cn=reader,dc=example,dc=test");
        var previous = rollout.getOrganizationAllowlist();
        var allowed = ldapAccess.getAllowedOrganizations();
        var endpoints = ldapAccess.getApprovedEndpoints();
        var approved = ldapAccess.getApprovedAuthentikEndpoints();
        boolean enabled = ldapAccess.isEnabled();
        try {
            rollout.setOrganizationAllowlist(Set.of(organization, other));
            ldapAccess.setEnabled(true);
            ldapAccess.setAllowedOrganizations(Set.of(organization, other));
            ldapAccess.setApprovedEndpoints(Map.of("work", Set.of(config.url())));
            ldapAccess.setApprovedAuthentikEndpoints(Map.of("work", List.of(config.url())));
            for (String org : List.of(organization, other)) {
                jdbc.update("INSERT INTO organization(id, slug, display_name, created_by) VALUES (?, ?, ?, ?)",
                        org, org, org, admin);
                jdbc.update("""
                        INSERT INTO organization_membership(id, organization_id, user_id, status, source_type)
                        VALUES (?, ?, ?, 'ACTIVE', 'MANUAL')
                        """, "admin-" + org, org, admin);
                jdbc.update("""
                        INSERT INTO organization_role_binding(id, organization_id, user_id, role, created_by)
                        VALUES (?, ?, ?, 'IDENTITY_ADMIN', ?)
                        """, "role-" + org, org, admin, admin);
            }
            activateLdap(organization, connection, admin, config);
            activateLdap(organization, second, admin, config);
            activateLdap(other, foreign, admin, config);
            var team = teamPolicy("authentik", "ORGANIZATION", organization, null);
            String uid = "Employee-ABC";
            String claim = reserveLdap(organization, connection, uid);
            String withdrawn = reserveLdap(organization, second, uid);
            assertThatThrownBy(() -> registrations.revoke(organization, connection, admin, withdrawn))
                    .isInstanceOf(DomainNotFoundException.class);
            registrations.revoke(organization, second, admin, withdrawn);
            assertThat(registrations.list(organization, second, admin, 0, 10).items()).singleElement()
                    .satisfies(item -> assertThat(item.status()).isEqualTo(Status.REVOKED));
            when(directory.authenticate(eq(config), anyString(), eq("employee"), anyString()))
                    .thenReturn(new LdapDirectoryIdentity(uid, "employee", "Employee", null));
            assertDenied(second, "employee");
            assertDenied(foreign, "employee");
            when(directory.authenticate(eq(config), anyString(), eq("employee"), anyString()))
                    .thenReturn(new LdapDirectoryIdentity("employee-abc", "employee", "Employee", null));
            assertDenied(connection, "employee");
            assertThat(registrations.list(organization, connection, admin, 0, 10).items()).singleElement()
                    .satisfies(item -> assertThat(item.status()).isEqualTo(Status.PENDING));

            var ready = new CyclicBarrier(2);
            when(directory.authenticate(eq(config), anyString(), eq("renamed"), anyString())).thenAnswer(call -> {
                ready.await(5, TimeUnit.SECONDS);
                return new LdapDirectoryIdentity(uid, "renamed", "Renamed", null);
            });
            HttpSession first;
            try (var workers = Executors.newFixedThreadPool(2)) {
                var one = workers.submit(() -> ldapLogin(connection, "renamed"));
                var two = workers.submit(() -> ldapLogin(connection, "renamed"));
                first = one.get(10, TimeUnit.SECONDS);
                assertThat(principal(two.get(10, TimeUnit.SECONDS)).userId()).isEqualTo(principal(first).userId());
            }
            String employee = principal(first).userId();
            assertThat(sessionGuard.isAllowed(first, principal(first))).isTrue();
            assertThat(jdbc.queryForObject("""
                    SELECT m.user_id FROM organization_membership m JOIN preprovisioned_login_subject p ON m.id = p.membership_id
                    WHERE p.id = ? AND p.status = 'CONSUMED' AND m.status = 'ACTIVE'
                    """, String.class, claim)).isEqualTo(employee);
            assertThatThrownBy(() -> registrations.revoke(organization, connection, admin, claim))
                    .isInstanceOf(DomainConflictException.class);
            assertDenied(connection, "employee");
            assertThat(jdbc.queryForList("SELECT subject_value FROM external_identity WHERE connection_id = ? "
                    + "AND subject_type = 'ldap_authentik_uid'", String.class, connection)).containsExactly(uid);

            var snapshot = ldapConnections.requireActive(organization, second);
            var coordinate = ldapConnections.coordinate(snapshot, uid);
            var assertion = new IdentityAssertion(coordinate.organizationId(), second, coordinate.issuer(),
                    coordinate.subject(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                    Set.of(), Instant.now(), Map.of());
            Runnable lock = () -> ldapConnections.lockCurrent(snapshot);
            assertThatThrownBy(() -> associations.linkVerifiedActor(assertion, admin, "admin-" + organization,
                    0, Instant.EPOCH, lock)).isInstanceOfSatisfying(EnterpriseIdentityAssociationException.class,
                    failure -> assertThat(failure.getFailure())
                            .isEqualTo(EnterpriseIdentityAssociationFailure.ACCOUNT_REAUTHENTICATION_REQUIRED));
            assertThat(bindings.list(organization, second, admin, 0, 10).items()).isEmpty();
            associations.linkVerifiedActor(assertion, admin, "admin-" + organization, 0, Instant.now().plusSeconds(30), lock);
            when(directory.authenticate(eq(config), anyString(), eq("linked"), anyString()))
                    .thenReturn(new LdapDirectoryIdentity(uid, "linked", "Existing", null));
            var linked = ldapLogin(second, "linked");
            assertThat(principal(linked).userId()).isEqualTo(admin);
            assertThat(sessionGuard.isAllowed(linked, principal(linked))).isTrue();
            assertDenied(foreign, "linked");
            for (String user : List.of(employee, admin)) {
                assertThat(facts(user)).noneMatch(fact -> "ORGANIZATION_BINDING".equals(fact.get("kind")));
                assertThat(workStates(user)).doesNotContainKey(team.namespaceId());
                assertThat(access.findRole(team.namespaceId(), user)).isEmpty();
            }
            var listed = bindings.list(organization, second, admin, 0, 10);
            assertThat(listed.total()).isOne();
            String binding = listed.items().getFirst().id();
            assertThatThrownBy(() -> bindings.revoke(organization, connection, binding, admin))
                    .isInstanceOf(DomainNotFoundException.class);
            bindings.revoke(organization, second, binding, admin);
            assertThat(sessionGuard.isAllowed(linked, principal(linked))).isFalse();
            assertDenied(second, "linked");
            assertThat(sessionGuard.isAllowed(first, principal(first))).isTrue();
        } finally {
            rollout.setOrganizationAllowlist(previous);
            ldapAccess.setEnabled(enabled);
            ldapAccess.setAllowedOrganizations(allowed);
            ldapAccess.setApprovedEndpoints(endpoints);
            ldapAccess.setApprovedAuthentikEndpoints(approved);
        }
    }

    private void activateLdap(String organization, String connection, String actor, LdapConnectionConfiguration config) {
        transactions.executeWithoutResult(status -> {
            jdbc.update("""
                    INSERT INTO login_connection(id, public_handle, scope_type, organization_id, display_name, adapter_key)
                    VALUES (?, ?, 'ORGANIZATION', ?, ?, 'ldap')
                    """, connection, connection, organization, connection);
            var now = Instant.now();
            long version = secrets.writeLdap(organization, connection, actor, new byte[] {1, 2, 3}, now);
            var revision = revisions.saveAndFlush(LoginConnectionRevision.createLdap(connection, 1, config, version, actor, now));
            jdbc.update("UPDATE login_connection SET status = 'ACTIVE', active_revision_id = ? WHERE id = ?",
                    revision.getId(), connection);
        });
    }

    private String reserveLdap(String organization, String connection, String uid) {
        String member = "pending-" + connection;
        jdbc.update("""
                INSERT INTO organization_membership(id, organization_id, status, source_type, display_name)
                VALUES (?, ?, 'PROVISIONED', 'MANUAL', 'Employee')
                """, member, organization);
        String claim = "claim-" + connection;
        jdbc.update("""
                INSERT INTO preprovisioned_login_subject(id, organization_id, membership_id, login_connection_id,
                    issuer, subject_type, subject_value, first_login_only)
                VALUES (?, ?, ?, ?, 'urn:skillhub:ldap:work', 'ldap_authentik_uid', ?, TRUE)
                """, claim, organization, member, connection, uid);
        return claim;
    }

    private HttpSession ldapLogin(String connection, String login) {
        var request = new MockHttpServletRequest();
        try {
            ldapAuth.login(connection, login, "fixture", "/", null, request);
            return request.getSession(false);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void assertDenied(String connection, String login) {
        assertThatThrownBy(() -> ldapLogin(connection, login)).isInstanceOf(AuthFlowException.class)
                .hasMessage("error.auth.enterprise.ldapLoginUnavailable");
    }

    private static PlatformPrincipal principal(HttpSession session) {
        return (PlatformPrincipal) session.getAttribute("platformPrincipal");
    }

    private void awaitAttempts(String user, Target target, int attempts) {
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> assertThat(jdbc.queryForObject("""
                SELECT w.attempt_count FROM namespace_enrollment_work w
                JOIN namespace_enrollment_fact f ON f.id = w.fact_id
                WHERE f.user_id = ? AND w.namespace_id = ?
                """, Integer.class, user, target.namespaceId())).isEqualTo(attempts));
    }

    private String registerLocal() {
        return localAuth.register("employee_" + suffix, "Example123!", "employee-" + suffix + "@example.test").userId();
    }

    private OAuthClaims claims(String label) {
        return new OAuthClaims("github", suffix + "-" + label, suffix + "@example.test", true, label, Map.of());
    }

    private Target teamPolicy(String label, String scope, String organization, String source) {
        long namespace = jdbc.queryForObject("""
                INSERT INTO namespace(slug, display_name, type, status) VALUES (?, ?, 'TEAM', 'ACTIVE') RETURNING id
                """, Long.class, label + "-" + suffix, label);
        long policy = jdbc.queryForObject("""
                INSERT INTO namespace_enrollment_policy(scope, organization_id, status, enabled_at)
                VALUES (?, ?, 'ENABLED', clock_timestamp()) RETURNING id
                """, Long.class, scope, organization);
        policies.add(policy);
        jdbc.update("INSERT INTO namespace_enrollment_target(policy_id, namespace_id, claimed) VALUES (?, ?, TRUE)",
                policy, namespace);
        if (source != null) {
            jdbc.update("INSERT INTO namespace_enrollment_source(policy_id, source_key) VALUES (?, ?)", policy, source);
        }
        return new Target(namespace, policy);
    }

    private List<Map<String, Object>> facts(String user) {
        return jdbc.queryForList("""
                SELECT kind, source_key, automatic_eligible FROM namespace_enrollment_fact WHERE user_id = ? ORDER BY kind
                """, user);
    }

    private Map<Long, String> workStates(String user) {
        return jdbc.query("""
                SELECT w.namespace_id, w.state FROM namespace_enrollment_work w
                JOIN namespace_enrollment_fact f ON f.id = w.fact_id WHERE f.user_id = ?
                """, (rs, row) -> Map.entry(rs.getLong("namespace_id"), rs.getString("state")), user).stream()
                .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private void assertGrant(String user, Target target) {
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> assertThat(access.findRole(target.namespaceId(), user))
                .as("work state: %s", jdbc.queryForList("""
                        SELECT w.state, w.attempt_count, w.failure_code FROM namespace_enrollment_work w
                        JOIN namespace_enrollment_fact f ON f.id = w.fact_id
                        WHERE f.user_id = ? AND w.namespace_id = ?
                        """, user, target.namespaceId())).contains(NamespaceRole.MEMBER));
    }

    private void blockGrant(Target target) {
        long namespaceId = target.namespaceId();
        jdbc.execute("ALTER TABLE namespace_enrollment_grant ADD CONSTRAINT fail_grant_" + namespaceId
                + " CHECK (namespace_id <> " + namespaceId + ")");
        blockedNamespaces.add(namespaceId);
    }

    private void unblockGrant(Target target) {
        long namespaceId = target.namespaceId();
        jdbc.execute("ALTER TABLE namespace_enrollment_grant DROP CONSTRAINT fail_grant_" + namespaceId);
        blockedNamespaces.remove(namespaceId);
    }

    private void makeDue(Target target) {
        jdbc.update("UPDATE namespace_enrollment_work SET next_attempt_at = clock_timestamp() WHERE policy_id = ?",
                target.policyId());
    }

    private void replaceIssuer(String connection, String issuer, int revision) {
        String revisionId = connection + "-" + revision;
        jdbc.update("""
                INSERT INTO login_connection_revision(id, connection_id, revision, adapter_contract_version,
                    config_schema_version, capabilities, typed_config)
                VALUES (?, ?, ?, '1.0', 1, '[]', jsonb_build_object('issuer', ?, 'clientId', 'test-client'))
                """, revisionId, connection, revision, issuer);
        jdbc.update("UPDATE login_connection SET status = 'ACTIVE', active_revision_id = ? WHERE id = ?",
                revisionId, connection);
    }

    private record Target(long namespaceId, long policyId) { }
}
