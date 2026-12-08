package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.service.NamespaceEnrollmentGrantService.Result.ALREADY_HAS_ACCESS;
import static com.iflytek.skillhub.service.NamespaceEnrollmentGrantService.Result.GRANTED;
import static com.iflytek.skillhub.service.NamespaceEnrollmentGrantService.Result.INELIGIBLE;
import static com.iflytek.skillhub.service.NamespaceEnrollmentGrantService.Result.RECONFIRMATION_REQUIRED;
import static com.iflytek.skillhub.service.NamespaceEnrollmentGrantService.Result.STALE_POLICY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.namespace.EffectiveNamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessGrantRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.infra.jpa.JdbcNamespaceEntitlementRepository;
import com.iflytek.skillhub.service.NamespaceEnrollmentGrantService.GrantRequest;
import com.iflytek.skillhub.service.NamespaceEnrollmentGrantService.Origin;
import com.iflytek.skillhub.service.NamespaceEnrollmentGrantService.Result;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest(properties = "skillhub.namespace.enrollment.enabled=true")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import({JdbcNamespaceEntitlementRepository.class, NamespaceAccessService.class, NamespaceEnrollmentGate.class,
        NamespaceEnrollmentGrantService.class, AuditLogService.class, NamespaceEnrollmentGrantPostgresTest.Dependencies.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
class NamespaceEnrollmentGrantPostgresTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> true);
    }

    @TestConfiguration
    static class Dependencies {
        @Bean Clock clock() { return Clock.systemUTC(); }
        @Bean ObjectMapper objectMapper() { return new ObjectMapper(); }
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired NamespaceEnrollmentGate gate;
    @Autowired NamespaceEnrollmentGrantService grants;
    @Autowired NamespaceAccessService access;
    @Autowired NamespaceAccessGrantRepository projection;
    private TransactionTemplate tx;

    @BeforeEach
    void enableGate() {
        gate.synchronizeConfiguration();
        tx = new TransactionTemplate(transactionManager);
    }

    @Test
    void projectsMemberAcrossReadSurfacesAndPreservesOnlyTheSameLifecycle() {
        Fixture f = fixture(true);
        GrantRequest original = automatic(f);
        assertThat(apply(original)).isEqualTo(GRANTED);
        assertThat(access.findRole(f.namespace(), f.user())).contains(NamespaceRole.MEMBER);
        assertThat(access.rolesForUser(f.user())).containsEntry(f.namespace(), NamespaceRole.MEMBER);
        assertThat(access.rolesForUsers(f.namespace(), List.of(f.user()))).containsEntry(f.user(), NamespaceRole.MEMBER);
        assertThat(projection.findActiveRoleGrantsForNamespace(f.namespace())).containsEntry(f.user(), NamespaceRole.MEMBER);
        assertThat(access.searchMembers(f.namespace(), f.actor(), "Employee", PageRequest.of(0, 10)).getContent())
                .extracting(EffectiveNamespaceMember::userId).containsExactly(f.user());

        jdbc.update("UPDATE namespace_enrollment_gate SET enabled = FALSE WHERE id = 1");
        assertThat(apply(original)).isEqualTo(STALE_POLICY);
        assertThat(access.findRole(f.namespace(), f.user())).contains(NamespaceRole.MEMBER);
        gate.synchronizeConfiguration();
        jdbc.update("UPDATE namespace_enrollment_policy SET status = 'PAUSED', revision = 2 WHERE id = ?", f.policy());
        assertThat(access.findRole(f.namespace(), f.user())).contains(NamespaceRole.MEMBER);

        jdbc.update("UPDATE organization_membership SET status = 'SUSPENDED' WHERE id = ?", f.member());
        assertThat(access.findRole(f.namespace(), f.user())).isEmpty();
        assertThat(access.searchMembers(f.namespace(), f.actor(), null, PageRequest.of(0, 10)).getContent()).isEmpty();
        jdbc.update("""
                UPDATE organization_membership SET status = 'ACTIVE', department = 'Renamed',
                       authority_version = authority_version + 1 WHERE id = ?
                """, f.member());
        assertThat(access.findRole(f.namespace(), f.user())).contains(NamespaceRole.MEMBER);
        assertThat(audits(f, "NAMESPACE_ENROLLMENT_REVOKED")).isZero();

        jdbc.update("INSERT INTO namespace_member (namespace_id, user_id, role) VALUES (?, ?, 'ADMIN')",
                f.namespace(), f.user());
        jdbc.update("UPDATE organization_membership SET status = 'DEPROVISIONED' WHERE id = ?", f.member());
        jdbc.update("UPDATE organization_membership SET status = 'ACTIVE' WHERE id = ?", f.member());
        assertThat(access.findRole(f.namespace(), f.user())).contains(NamespaceRole.ADMIN);
        jdbc.update("DELETE FROM namespace_member WHERE namespace_id = ? AND user_id = ?", f.namespace(), f.user());
        assertThat(access.findRole(f.namespace(), f.user())).isEmpty();
        assertThat(audits(f, "NAMESPACE_ENROLLMENT_REVOKED")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT termination_reason FROM namespace_enrollment_grant WHERE policy_id = ?",
                String.class, f.policy())).isEqualTo("MEMBERSHIP_REMOVED");
    }

    @Test
    void repointingTheActiveConnectionInvalidatesGrantAndFrozenEvidenceWithoutResurrection() {
        Fixture f = fixture(true);
        GrantRequest original = automatic(f);
        assertThat(apply(original)).isEqualTo(GRANTED);
        revise(f, 2, "https://issuer.example", "client");
        assertThat(access.findRole(f.namespace(), f.user())).contains(NamespaceRole.MEMBER);
        assertThat(audits(f, "NAMESPACE_ENROLLMENT_REVOKED")).isZero();
        jdbc.update("UPDATE login_connection SET status = 'SUSPENDED' WHERE id = ?", f.connection());
        assertThat(access.findRole(f.namespace(), f.user())).isEmpty();
        jdbc.update("UPDATE login_connection SET status = 'ACTIVE' WHERE id = ?", f.connection());
        assertThat(access.findRole(f.namespace(), f.user())).contains(NamespaceRole.MEMBER);

        revise(f, 3, "https://replacement.example", "another-client");
        revise(f, 4, "https://issuer.example", "client");
        assertThat(access.findRole(f.namespace(), f.user())).isEmpty();
        assertThat(apply(original)).isEqualTo(INELIGIBLE);
        assertThat(audits(f, "NAMESPACE_ENROLLMENT_REVOKED")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM namespace_enrollment_verified_binding WHERE user_id = ?",
                Long.class, f.user())).isZero();

        jdbc.update("UPDATE external_identity SET last_authenticated_at = clock_timestamp() WHERE id = ?", f.binding());
        assertThat(apply(original)).isEqualTo(INELIGIBLE);
        assertThat(apply(backfill(f, true))).isEqualTo(GRANTED);
        revise(f, 5, "https://issuer.example", "changed-client");
        assertThat(access.findRole(f.namespace(), f.user())).isEmpty();
        assertThat(audits(f, "NAMESPACE_ENROLLMENT_REVOKED")).isEqualTo(2);

        jdbc.update("UPDATE external_identity SET last_authenticated_at = clock_timestamp() WHERE id = ?", f.binding());
        assertThat(apply(backfill(f, true))).isEqualTo(GRANTED);
        jdbc.update("DELETE FROM external_identity WHERE id = ?", f.binding());
        insertIdentity(f);
        assertThat(access.findRole(f.namespace(), f.user())).isEmpty();
        assertThat(audits(f, "NAMESPACE_ENROLLMENT_REVOKED")).isEqualTo(3);
    }

    @Test
    void deploymentEnterpriseBackfillRequiresTheExactActiveMembership() {
        Fixture f = fixture(true);
        jdbc.update("""
                UPDATE namespace_enrollment_policy SET scope = 'EXTERNAL_SOURCES', organization_id = NULL WHERE id = ?
                """, f.policy());
        jdbc.update("INSERT INTO namespace_enrollment_source (policy_id, source_key) VALUES (?, ?)", f.policy(), f.source());

        jdbc.update("UPDATE organization_membership SET status = 'SUSPENDED' WHERE id = ?", f.member());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM namespace_enrollment_verified_binding WHERE user_id = ?",
                Long.class, f.user())).isZero();
        assertThat(apply(backfill(f, false))).isEqualTo(INELIGIBLE);
        assertThat(audits(f, "NAMESPACE_ENROLLMENT_GRANTED")).isZero();

        jdbc.update("UPDATE organization_membership SET status = 'ACTIVE' WHERE id = ?", f.member());
        GrantRequest original = backfill(f, false);
        assertThat(apply(original)).isEqualTo(GRANTED);
        assertThat(access.findRole(f.namespace(), f.user())).contains(NamespaceRole.MEMBER);
        jdbc.update("UPDATE organization_membership SET status = 'SUSPENDED' WHERE id = ?", f.member());
        assertThat(access.findRole(f.namespace(), f.user())).isEmpty();
        jdbc.update("UPDATE organization_membership SET status = 'ACTIVE' WHERE id = ?", f.member());
        assertThat(access.findRole(f.namespace(), f.user())).contains(NamespaceRole.MEMBER);

        jdbc.update("UPDATE organization_membership SET status = 'DEPROVISIONED' WHERE id = ?", f.member());
        jdbc.update("UPDATE organization_membership SET status = 'ACTIVE' WHERE id = ?", f.member());
        assertThat(access.findRole(f.namespace(), f.user())).isEmpty();
        assertThat(apply(original)).isEqualTo(INELIGIBLE);
        assertThat(apply(backfill(f, false))).isEqualTo(RECONFIRMATION_REQUIRED);
        assertThat(apply(backfill(f, true))).isEqualTo(GRANTED);
        assertThat(audits(f, "NAMESPACE_ENROLLMENT_REVOKED")).isEqualTo(1);
    }

    @Test
    void commitsGrantWithAuditAndRequiresAnExplicitSnapshotAfterWithdrawal() {
        Fixture f = fixture(false);
        GrantRequest original = automatic(f);
        tx.executeWithoutResult(status -> {
            assertThat(grants.apply(original)).isEqualTo(GRANTED);
            status.setRollbackOnly();
        });
        assertThat(access.findRole(f.namespace(), f.user())).isEmpty();
        assertThat(audits(f, "NAMESPACE_ENROLLMENT_GRANTED")).isZero();
        assertThat(apply(original)).isEqualTo(GRANTED);
        assertThat(apply(original)).isEqualTo(ALREADY_HAS_ACCESS);
        assertThat(audits(f, "NAMESPACE_ENROLLMENT_GRANTED")).isEqualTo(1);

        GrantRequest oldPreview = backfill(f, true);
        long grantId = jdbc.queryForObject("SELECT id FROM namespace_enrollment_grant WHERE policy_id = ?", Long.class, f.policy());
        tx.executeWithoutResult(status -> {
            lock("namespace_enrollment_policy", f.policy());
            lock("namespace", f.namespace());
            assertThat(grants.revoke(f.policy(), f.namespace(), f.user(), grantId, f.actor())).isTrue();
            assertThat(grants.revoke(f.policy(), f.namespace(), f.user(), grantId, f.actor())).isFalse();
        });
        assertThat(apply(original)).isEqualTo(RECONFIRMATION_REQUIRED);
        assertThat(apply(oldPreview)).isEqualTo(RECONFIRMATION_REQUIRED);
        assertThat(apply(backfill(f, false))).isEqualTo(RECONFIRMATION_REQUIRED);
        assertThat(apply(backfill(f, true))).isEqualTo(GRANTED);
        assertThat(audits(f, "NAMESPACE_ENROLLMENT_GRANTED")).isEqualTo(2);
        assertThat(audits(f, "NAMESPACE_ENROLLMENT_REVOKED")).isEqualTo(1);
    }

    @Test
    void waitsForManualAndDirectoryWritersAndAvoidsAnIndependentFallback() throws Exception {
        Fixture manual = fixture(false);
        writerWins(manual, () -> jdbc.update("INSERT INTO namespace_member (namespace_id, user_id, role) VALUES (?, ?, 'ADMIN')",
                manual.namespace(), manual.user()));
        assertThat(access.findRole(manual.namespace(), manual.user())).contains(NamespaceRole.ADMIN);
        jdbc.update("DELETE FROM namespace_member WHERE namespace_id = ? AND user_id = ?", manual.namespace(), manual.user());
        assertThat(access.findRole(manual.namespace(), manual.user())).isEmpty();

        Fixture directory = fixture(true);
        jdbc.update("""
                INSERT INTO directory_connection (id, organization_id, secret_hash, token_hint, created_by)
                VALUES (?, ?, repeat('0', 64), 'test', ?)
                """, directory.connection(), directory.org(), directory.actor());
        jdbc.update("""
                INSERT INTO organization_namespace_entitlement_mapping
                    (id, organization_id, directory_connection_id, external_group_id, namespace_id,
                     namespace_role, status, created_by, updated_by, created_at, updated_at)
                VALUES (?, ?, ?, 'group', ?, 'MEMBER', 'ACTIVE', ?, ?, clock_timestamp(), clock_timestamp())
                """, directory.binding(), directory.org(), directory.connection(), directory.namespace(), directory.actor(), directory.actor());
        writerWins(directory, () -> jdbc.update("""
                INSERT INTO organization_namespace_entitlement_grant
                    (id, organization_id, mapping_id, directory_connection_id, external_group_id, namespace_id,
                     user_id, namespace_role, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'group', ?, ?, 'MEMBER', 'ACTIVE', clock_timestamp(), clock_timestamp())
                """, directory.member(), directory.org(), directory.binding(), directory.connection(), directory.namespace(), directory.user()));
        assertThat(access.findRole(directory.namespace(), directory.user())).contains(NamespaceRole.MEMBER);
        jdbc.update("UPDATE organization_namespace_entitlement_grant SET status = 'REVOKED' WHERE id = ?", directory.member());
        assertThat(access.findRole(directory.namespace(), directory.user())).isEmpty();
    }

    private void writerWins(Fixture f, Runnable independentWriter) throws Exception {
        GrantRequest request = automatic(f);
        CompletableFuture<Result> contender = tx.execute(status -> {
            lock("namespace", f.namespace());
            independentWriter.run();
            int blocker = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
            CompletableFuture<Result> pending = CompletableFuture.supplyAsync(() -> apply(request));
            await().atMost(Duration.ofSeconds(5)).until(() -> jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid))
                                    AND query LIKE '%namespace_enrollment_target%')
                    """, Boolean.class, blocker));
            return pending;
        });
        assertThat(contender.get(5, TimeUnit.SECONDS)).isEqualTo(ALREADY_HAS_ACCESS);
        assertThat(audits(f, "NAMESPACE_ENROLLMENT_GRANTED")).isZero();
    }

    private void lock(String table, long id) {
        jdbc.queryForObject("SELECT id FROM " + table + " WHERE id = ? FOR UPDATE", Long.class, id);
    }

    private Fixture fixture(boolean organizationPolicy) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String actor = "actor-" + suffix;
        String user = "employee-" + suffix;
        String org = "org-" + suffix;
        String member = "member-" + suffix;
        String binding = "binding-" + suffix;
        String connection = "connection-" + suffix;
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES (?, 'Administrator'), (?, 'Employee')", actor, user);
        long ns = jdbc.queryForObject("""
                INSERT INTO namespace (slug, display_name, type, created_by) VALUES (?, 'Enrollment', 'TEAM', ?) RETURNING id
                """, Long.class, "team-" + suffix, actor);
        if (organizationPolicy) {
            jdbc.update("INSERT INTO organization (id, slug, display_name, created_by) VALUES (?, ?, 'Organization', ?)", org, org, actor);
            jdbc.update("""
                    INSERT INTO organization_membership (id, organization_id, user_id, status, source_type)
                    VALUES (?, ?, ?, 'ACTIVE', 'DIRECTORY')
                    """, member, org, user);
            jdbc.update("""
                    INSERT INTO login_connection (id, public_handle, scope_type, organization_id, display_name, adapter_key)
                    VALUES (?, ?, 'ORGANIZATION', ?, 'Enrollment OIDC', 'oidc-standard')
                    """, connection, connection, org);
        }
        long policy = jdbc.queryForObject("""
                INSERT INTO namespace_enrollment_policy (organization_id, scope, status, enabled_at)
                VALUES (?, ?, 'ENABLED', clock_timestamp()) RETURNING id
                """, Long.class, organizationPolicy ? org : null, organizationPolicy ? "ORGANIZATION" : "ALL_ACCOUNTS");
        jdbc.update("INSERT INTO namespace_enrollment_target (policy_id, namespace_id, claimed) VALUES (?, ?, TRUE)", policy, ns);
        Fixture f = new Fixture(actor, user, organizationPolicy ? org : null, organizationPolicy ? member : null,
                organizationPolicy ? binding : null, organizationPolicy ? connection : null, ns, policy);
        if (organizationPolicy) {
            revise(f, 1, "https://issuer.example", "client");
            insertIdentity(f);
        }
        return f;
    }

    private void insertIdentity(Fixture f) {
        jdbc.update("""
                INSERT INTO external_identity (id, organization_id, connection_id, issuer, subject_type,
                                               subject_value, user_id, last_authenticated_at)
                VALUES (?, ?, ?, 'https://issuer.example', 'oidc', ?, ?, clock_timestamp())
                """, f.binding(), f.org(), f.connection(), f.user(), f.user());
    }

    private void revise(Fixture f, int revision, String issuer, String clientId) {
        String id = f.connection() + "-r" + revision;
        jdbc.update("""
                INSERT INTO login_connection_revision
                    (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities, typed_config)
                VALUES (?, ?, ?, '1.0', 1, '[]'::jsonb, jsonb_build_object('issuer', ?::text, 'clientId', ?::text))
                """, id, f.connection(), revision, issuer, clientId);
        jdbc.update("UPDATE login_connection SET status = 'ACTIVE', active_revision_id = ? WHERE id = ?", id, f.connection());
    }

    private GrantRequest automatic(Fixture f) {
        long fact = jdbc.queryForObject("""
                INSERT INTO namespace_enrollment_fact
                    (user_id, organization_id, kind, source_key, organization_member_id, external_identity_id,
                     membership_lifecycle, external_identity_lifecycle, occurred_at, automatic_eligible)
                VALUES (?, ?, ?, ?, ?, ?, (SELECT namespace_enrollment_lifecycle FROM organization_membership WHERE id = ?),
                        (SELECT namespace_enrollment_lifecycle FROM external_identity WHERE id = ?), clock_timestamp(), TRUE)
                RETURNING id
                """, Long.class, f.user(), f.org(), f.org() == null ? "ACTIVATION" : "ORGANIZATION_BINDING",
                f.source(), f.member(), f.binding(), f.member(), f.binding());
        jdbc.update("INSERT INTO namespace_enrollment_work (fact_id, policy_id, revision, namespace_id) VALUES (?, ?, 1, ?)",
                fact, f.policy(), f.namespace());
        return new GrantRequest(f.policy(), 1, f.namespace(), f.user(), f.member(), f.binding(), null, f.source(),
                Origin.AUTOMATIC, null, null, fact, false, null);
    }

    private GrantRequest backfill(Fixture f, boolean reconfirmed) {
        UUID id = UUID.randomUUID();
        OffsetDateTime createdAt = jdbc.queryForObject("""
                INSERT INTO namespace_enrollment_backfill_preview (id, policy_id, revision, actor_id, selection,
                    enrollment_epoch, created_at, expires_at)
                VALUES (?, ?, 1, ?, 'EXPLICIT', (SELECT changed_at FROM namespace_enrollment_gate WHERE id = 1),
                    clock_timestamp(), clock_timestamp() + interval '15 minutes')
                RETURNING created_at
                """, OffsetDateTime.class, id, f.policy(), f.actor());
        jdbc.update("""
                INSERT INTO namespace_enrollment_backfill_item (preview_id, user_id, username, namespace_id, status,
                    reconsidered, source_key, organization_member_id, external_identity_id, membership_lifecycle,
                    external_identity_lifecycle)
                VALUES (?, ?, 'Employee', ?, 'PENDING', ?, ?, ?, ?,
                    (SELECT namespace_enrollment_lifecycle FROM organization_membership WHERE id = ?),
                    (SELECT namespace_enrollment_lifecycle FROM external_identity WHERE id = ?))
                """, id, f.user(), f.namespace(), reconfirmed, f.source(), f.member(), f.binding(), f.member(), f.binding());
        long run = jdbc.queryForObject("INSERT INTO namespace_enrollment_backfill_run (preview_id) VALUES (?) RETURNING id",
                Long.class, id);
        return new GrantRequest(f.policy(), 1, f.namespace(), f.user(), f.member(), f.binding(), null, f.source(),
                Origin.BACKFILL, f.actor(), run, null, reconfirmed, createdAt.toInstant());
    }

    private Result apply(GrantRequest request) {
        return tx.execute(status -> {
            jdbc.execute("SET LOCAL lock_timeout = '7s'");
            return grants.apply(request);
        });
    }

    private long audits(Fixture f, String action) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action = ? AND target_ref = ?",
                Long.class, action, f.user());
    }

    private record Fixture(String actor, String user, String org, String member, String binding, String connection,
                           long namespace, long policy) {
        String source() { return connection == null ? null : "enterprise:" + connection; }
    }
}
