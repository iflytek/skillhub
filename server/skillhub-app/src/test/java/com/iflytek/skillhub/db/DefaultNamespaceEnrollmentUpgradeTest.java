package com.iflytek.skillhub.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.iflytek.skillhub.support.PostgresTestImage;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class DefaultNamespaceEnrollmentUpgradeTest {

    @Container
    private final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Test
    void upgradePreservesLegacyMembershipsAndDoesNotEnrollExistingAccounts() {
        var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion("141")).load().migrate();
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("""
                INSERT INTO user_account (id, display_name) VALUES
                  ('enrollment-owner', 'Team owner'), ('enrollment-employee', 'Existing employee'),
                  ('enrollment-contractor', 'Existing contractor')
                """);
        jdbc.update("""
                INSERT INTO identity_binding (user_id, provider_code, subject)
                VALUES ('enrollment-employee', 'fixture-oidc', 'previously-bound-employee')
                """);
        jdbc.update("""
                INSERT INTO organization (id, slug, display_name, created_by)
                VALUES ('enrollment-org', 'enrollment-org', 'Existing organization', 'enrollment-owner')
                """);
        jdbc.update("""
                INSERT INTO directory_connection (id, organization_id, protocol, status, secret_version, created_by)
                VALUES ('enrollment-directory', 'enrollment-org', 'FEISHU', 'ACTIVE', 0, 'enrollment-owner')
                """);
        Long team = jdbc.queryForObject("""
                INSERT INTO namespace (slug, display_name, type)
                VALUES ('enrollment-team', 'Existing team', 'TEAM') RETURNING id
                """, Long.class);
        jdbc.update("""
                INSERT INTO namespace_member (namespace_id, user_id, role)
                VALUES (?, 'enrollment-owner', 'OWNER'), (?, 'enrollment-employee', 'ADMIN')
                """, team, team);
        jdbc.update("""
                INSERT INTO organization_namespace_entitlement_mapping
                    (id, organization_id, directory_connection_id, external_group_id, namespace_id,
                     namespace_role, status, created_by, updated_by, created_at, updated_at)
                VALUES ('enrollment-mapping', 'enrollment-org', 'enrollment-directory', 'contractors',
                        ?, 'MEMBER', 'ACTIVE', 'enrollment-owner', 'enrollment-owner', now(), now())
                """, team);
        jdbc.update("""
                INSERT INTO organization_namespace_entitlement_grant
                    (id, organization_id, mapping_id, directory_connection_id, external_group_id, namespace_id,
                     user_id, namespace_role, status, created_at, updated_at)
                VALUES ('enrollment-existing-grant', 'enrollment-org', 'enrollment-mapping', 'enrollment-directory',
                        'contractors', ?, 'enrollment-contractor', 'MEMBER', 'ACTIVE', now(), now())
                """, team);

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.queryForList("""
                SELECT user_id || ':' || role FROM namespace_member WHERE namespace_id = ? ORDER BY user_id
                """, String.class, team)).containsExactly("enrollment-employee:ADMIN", "enrollment-owner:OWNER");
        assertThat(jdbc.queryForList("""
                SELECT user_id || ':' || namespace_role || ':' || status
                FROM organization_namespace_entitlement_grant WHERE namespace_id = ?
                """, String.class, team)).containsExactly("enrollment-contractor:MEMBER:ACTIVE");
        assertThat(jdbc.queryForList("""
                SELECT provider_code FROM identity_binding WHERE user_id = 'enrollment-employee'
                """, String.class)).containsExactly("fixture-oidc");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM namespace_enrollment_policy", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM namespace_enrollment_effective_grant", Long.class)).isZero();
    }

    @Test
    void enrollmentTablesPreserveArchivedPolicyAndOrdinaryBackfillHistory() {
        var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        var flyway = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration");
        flyway.target(MigrationVersion.fromVersion("142")).load().migrate();
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("""
                INSERT INTO user_account (id, display_name) VALUES
                  ('history-owner', 'Team owner'), ('history-employee', 'Former grantee')
                """);
        jdbc.update("""
                INSERT INTO organization (id, slug, display_name, created_by)
                VALUES ('history-org', 'history-org', 'Historical organization', 'history-owner')
                """);
        Long team = jdbc.queryForObject("""
                INSERT INTO namespace (slug, display_name, type)
                VALUES ('history-team', 'Historical team', 'TEAM') RETURNING id
                """, Long.class);
        Long policy = jdbc.queryForObject("""
                INSERT INTO namespace_enrollment_policy (organization_id, scope, status, revision, enabled_at, created_at, updated_at)
                VALUES ('history-org', 'ORGANIZATION', 'ARCHIVED', 3, '2026-01-01T10:00:00Z',
                        '2026-01-01T09:00:00Z', '2026-01-02T10:00:00Z') RETURNING id
                """, Long.class);
        jdbc.update("""
                INSERT INTO namespace_enrollment_target (policy_id, namespace_id, claimed, removed_at)
                VALUES (?, ?, FALSE, '2026-01-02T10:00:00Z')
                """, policy, team);
        UUID preview = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO namespace_enrollment_backfill_preview
                    (id, policy_id, revision, actor_id, selection, enrollment_epoch, created_at, expires_at)
                VALUES (?, ?, 2, 'history-owner', 'SELECTED', '2026-01-01T09:00:00Z',
                        '2026-01-01T10:05:00Z', '2026-01-01T10:35:00Z')
                """, preview, policy);
        jdbc.update("""
                INSERT INTO namespace_enrollment_backfill_item
                    (preview_id, user_id, username, namespace_id, status, source_key, organization_member_id,
                     external_identity_id, membership_lifecycle, external_identity_lifecycle, updated_at)
                VALUES (?, 'history-employee', 'Former grantee', ?, 'GRANTED', 'enterprise:history-connection',
                        'history-membership', 'history-identity', 7, 8, '2026-01-01T10:06:00Z')
                """, preview, team);
        Long run = jdbc.queryForObject("""
                INSERT INTO namespace_enrollment_backfill_run (preview_id, status, created_at, updated_at)
                VALUES (?, 'COMPLETED', '2026-01-01T10:06:00Z', '2026-01-01T10:06:00Z') RETURNING id
                """, Long.class, preview);
        jdbc.update("""
                INSERT INTO namespace_enrollment_grant
                    (policy_id, revision, namespace_id, user_id, organization_id, organization_member_id,
                     external_identity_id, membership_lifecycle, external_identity_lifecycle, source_key, origin,
                     actor_user_id, run_id, granted_at, terminated_at, termination_reason)
                VALUES (?, 2, ?, 'history-employee', 'history-org', 'history-membership', 'history-identity',
                        7, 8, 'enterprise:history-connection', 'BACKFILL', 'history-owner', ?,
                        '2026-01-01T10:06:00Z', '2026-01-02T10:00:00Z', 'POLICY_ARCHIVED')
                """, policy, team, run);

        var oldPolicy = jdbc.queryForMap("SELECT * FROM namespace_enrollment_policy");
        var oldTarget = jdbc.queryForMap("SELECT * FROM namespace_enrollment_target");
        var oldPreview = jdbc.queryForMap("SELECT * FROM namespace_enrollment_backfill_preview");
        var oldItem = jdbc.queryForMap("SELECT * FROM namespace_enrollment_backfill_item");
        var oldRun = jdbc.queryForMap("SELECT * FROM namespace_enrollment_backfill_run");
        var oldGrant = jdbc.queryForMap("SELECT * FROM namespace_enrollment_grant");

        flyway.target(MigrationVersion.fromVersion("144")).load().migrate();

        assertThat(jdbc.queryForMap("SELECT * FROM namespace_enrollment_policy"))
                .containsAllEntriesOf(oldPolicy)
                .containsEntry("predecessor_policy_id", null)
                .containsEntry("predecessor_policy_revision", null);
        assertThat(jdbc.queryForMap("SELECT * FROM namespace_enrollment_target")).isEqualTo(oldTarget);
        assertThat(jdbc.queryForMap("SELECT * FROM namespace_enrollment_backfill_preview"))
                .containsAllEntriesOf(oldPreview)
                .containsEntry("predecessor_policy_id", null)
                .containsEntry("predecessor_policy_revision", null);
        assertThat(jdbc.queryForMap("SELECT * FROM namespace_enrollment_backfill_item"))
                .containsAllEntriesOf(oldItem)
                .containsEntry("predecessor_grant_id", null)
                .containsEntry("predecessor_grant_revision", null)
                .containsEntry("predecessor_grant_terminated_at", null);
        assertThat(jdbc.queryForMap("SELECT * FROM namespace_enrollment_backfill_run")).isEqualTo(oldRun);
        assertThat(jdbc.queryForMap("SELECT * FROM namespace_enrollment_grant"))
                .containsAllEntriesOf(oldGrant)
                .containsEntry("predecessor_grant_id", null);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM namespace_enrollment_effective_grant", Long.class)).isZero();

        UUID abandoned = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO namespace_enrollment_backfill_preview
                    (id, policy_id, revision, actor_id, selection, enrollment_epoch, created_at, expires_at)
                SELECT ?, policy_id, revision, actor_id, selection, enrollment_epoch, created_at, expires_at
                FROM namespace_enrollment_backfill_preview WHERE id = ?
                """, abandoned, preview);
        jdbc.update("""
                INSERT INTO namespace_enrollment_backfill_item (preview_id, user_id, username, namespace_id, status)
                VALUES (?, 'history-employee', 'Former grantee', ?, 'PENDING')
                """, abandoned, team);
        var v144Previews = jdbc.queryForList("SELECT * FROM namespace_enrollment_backfill_preview ORDER BY id");
        var v144Items = jdbc.queryForList("SELECT * FROM namespace_enrollment_backfill_item ORDER BY preview_id");
        var v144Grant = jdbc.queryForMap("SELECT * FROM namespace_enrollment_grant");

        flyway.target(MigrationVersion.fromVersion("144")).load().migrate();

        assertThat(jdbc.queryForObject("""
                SELECT indexdef FROM pg_indexes WHERE schemaname = current_schema()
                  AND indexname = 'idx_namespace_enrollment_backfill_preview_expiry'
                """, String.class)).endsWith("USING btree (expires_at, id)");
        assertThat(jdbc.queryForList("SELECT * FROM namespace_enrollment_backfill_preview ORDER BY id")).isEqualTo(v144Previews);
        assertThat(jdbc.queryForList("SELECT * FROM namespace_enrollment_backfill_item ORDER BY preview_id")).isEqualTo(v144Items);
        assertThat(jdbc.queryForMap("SELECT * FROM namespace_enrollment_backfill_run")).isEqualTo(oldRun);
        assertThat(jdbc.queryForMap("SELECT * FROM namespace_enrollment_grant")).isEqualTo(v144Grant);
    }
}
