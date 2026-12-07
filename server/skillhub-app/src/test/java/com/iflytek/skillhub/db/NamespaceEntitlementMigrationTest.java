package com.iflytek.skillhub.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.skillhub.support.PostgresTestImage;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class NamespaceEntitlementMigrationTest {

    @Container
    private final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Test
    void constrainsMappingsGrantsAndRunsToTheirOwningTenant() {
        var dataSource = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        migrate(dataSource, "137");
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES ('user-a', 'A'), ('user-b', 'B')");
        jdbc.update("""
                INSERT INTO organization (id, slug, display_name, created_by)
                VALUES ('org-a', 'org-a', 'A', 'user-a'), ('org-b', 'org-b', 'B', 'user-a')
                """);
        jdbc.update("""
                INSERT INTO directory_connection
                    (id, organization_id, protocol, status, secret_version, created_by)
                VALUES ('directory-a', 'org-a', 'FEISHU', 'ACTIVE', 0, 'user-a')
                """);
        jdbc.update("""
                INSERT INTO namespace (slug, display_name, type)
                VALUES ('team-a', 'Team A', 'TEAM'), ('team-b', 'Team B', 'TEAM')
                """);

        migrate(dataSource, "138");

        jdbc.update("""
                INSERT INTO organization_namespace_entitlement_mapping
                    (id, organization_id, directory_connection_id, external_group_id, namespace_id,
                     namespace_role, status, created_by, updated_by, created_at, updated_at)
                SELECT 'mapping-a', 'org-a', 'directory-a', 'group-a', id, 'MEMBER', 'ACTIVE',
                       'user-a', 'user-a', now(), now()
                  FROM namespace WHERE slug = 'team-a'
                """);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO organization_namespace_entitlement_mapping
                    (id, organization_id, directory_connection_id, external_group_id, namespace_id,
                     namespace_role, status, created_by, updated_by, created_at, updated_at)
                SELECT 'mapping-dup', 'org-a', 'directory-a', 'group-a', id, 'ADMIN', 'ACTIVE',
                       'user-a', 'user-a', now(), now()
                  FROM namespace WHERE slug = 'team-a'
                """)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO organization_namespace_entitlement_mapping
                    (id, organization_id, directory_connection_id, external_group_id, namespace_id,
                     namespace_role, status, created_by, updated_by, created_at, updated_at)
                SELECT 'mapping-bad', 'org-a', 'directory-a', 'group-b', id, 'MEMBER', 'BROKEN',
                       'user-a', 'user-a', now(), now()
                  FROM namespace WHERE slug = 'team-b'
                """)).isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("""
                INSERT INTO organization_namespace_entitlement_grant
                    (id, organization_id, mapping_id, directory_connection_id, external_group_id,
                     namespace_id, user_id, namespace_role, status, created_at, updated_at)
                SELECT 'grant-a', 'org-a', 'mapping-a', 'directory-a', 'group-a', id, 'user-a',
                       'MEMBER', 'ACTIVE', now(), now()
                  FROM namespace WHERE slug = 'team-a'
                """);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO organization_namespace_entitlement_grant
                    (id, organization_id, mapping_id, directory_connection_id, external_group_id,
                     namespace_id, user_id, namespace_role, status, created_at, updated_at)
                SELECT 'grant-dup', 'org-a', 'mapping-a', 'directory-a', 'group-a', id, 'user-a',
                       'ADMIN', 'ACTIVE', now(), now()
                  FROM namespace WHERE slug = 'team-a'
                """)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO organization_namespace_entitlement_grant
                    (id, organization_id, mapping_id, directory_connection_id, external_group_id,
                     namespace_id, user_id, namespace_role, status, created_at, updated_at)
                SELECT 'grant-cross-org', 'org-b', 'mapping-a', 'directory-a', 'group-a', id, 'user-b',
                       'MEMBER', 'ACTIVE', now(), now()
                  FROM namespace WHERE slug = 'team-a'
                """)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO organization_namespace_entitlement_grant
                    (id, organization_id, mapping_id, directory_connection_id, external_group_id,
                     namespace_id, user_id, namespace_role, status, created_at, updated_at)
                SELECT 'grant-cross-namespace', 'org-a', 'mapping-a', 'directory-a', 'group-a', id,
                       'user-b', 'MEMBER', 'ACTIVE', now(), now()
                  FROM namespace WHERE slug = 'team-b'
                """)).isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("""
                INSERT INTO organization_namespace_entitlement_run
                    (id, organization_id, mapping_id, status, mapping_revision, source_revision,
                     namespace_revision, changes, created_by, created_at)
                VALUES ('run-a', 'org-a', 'mapping-a', 'PREVIEWED', 0, '0', 0, '[]', 'user-a', now())
                """);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO organization_namespace_entitlement_run
                    (id, organization_id, mapping_id, status, mapping_revision, source_revision,
                     namespace_revision, changes, created_by, created_at)
                VALUES ('run-bad', 'org-a', 'mapping-a', 'BROKEN', 0, '0', 0, '[]', 'user-a', now())
                """)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO organization_namespace_entitlement_run
                    (id, organization_id, mapping_id, status, mapping_revision, source_revision,
                     namespace_revision, changes, created_by, created_at)
                VALUES ('run-cross-org', 'org-b', 'mapping-a', 'PREVIEWED', 0, '0', 0, '[]',
                        'user-b', now())
                """)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void upgradeCarriesOnlyCurrentV141ApprovalsAcrossProfileAndCredentialUpdates() {
        var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        migrate(dataSource, "141");
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES ('owner', 'Owner')");
        jdbc.update("INSERT INTO organization (id, slug, display_name, created_by) VALUES ('org', 'org', 'Org', 'owner')");
        jdbc.update("""
                INSERT INTO directory_connection (id, organization_id, status, secret_hash, token_hint, created_by, authority_version)
                VALUES ('source', 'org', 'ACTIVE', repeat('a', 64), 'hint', 'owner', 2)
                """);
        jdbc.update("""
                INSERT INTO organization_membership (id, organization_id, status, source_type, source_id, authority_version)
                SELECT id, 'org', 'PROVISIONED', 'DIRECTORY', 'source:' || id, 4
                FROM (VALUES ('current'), ('stale-member'), ('stale-connection')) members(id)
                """);
        jdbc.update("""
                INSERT INTO directory_group (id, organization_id, directory_connection_id, external_id, created_at, updated_at)
                VALUES ('group', 'org', 'source', 'engineering', now(), now())
                """);
        jdbc.update("""
                INSERT INTO directory_group_member (organization_id, directory_connection_id, group_id, membership_id)
                SELECT 'org', 'source', 'group', id FROM organization_membership WHERE organization_id = 'org'
                """);
        Long team = jdbc.queryForObject("""
                INSERT INTO namespace (slug, display_name, type) VALUES ('team', 'Team', 'TEAM') RETURNING id
                """, Long.class);
        jdbc.update("""
                INSERT INTO organization_namespace_entitlement_mapping
                    (id, organization_id, directory_connection_id, external_group_id, namespace_id,
                     namespace_role, status, created_by, updated_by, created_at, updated_at)
                VALUES ('mapping', 'org', 'source', 'engineering', ?, 'MEMBER', 'ACTIVE', 'owner', 'owner', now(), now())
                """, team);
        jdbc.update("""
                INSERT INTO organization_namespace_entitlement_run
                    (id, organization_id, mapping_id, status, mapping_revision, source_revision,
                     namespace_revision, changes, created_by, created_at)
                VALUES ('applied', 'org', 'mapping', 'APPLIED', 0, 'revision', 0, '[]', 'owner', now())
                """);
        jdbc.update("""
                INSERT INTO organization_namespace_entitlement_approval
                    (mapping_id, membership_id, organization_id, directory_connection_id, external_group_id,
                     group_id, namespace_id, namespace_role, mapping_revision, membership_authority_version,
                     connection_authority_version, run_id, approved_by)
                SELECT 'mapping', id, 'org', 'source', 'engineering', 'group', ?, 'MEMBER', 0,
                       CASE WHEN id = 'stale-member' THEN 3 ELSE 4 END,
                       CASE WHEN id = 'stale-connection' THEN 1 ELSE 2 END, 'applied', 'owner'
                  FROM organization_membership WHERE organization_id = 'org'
                """, team);

        migrate(dataSource, "142");
        String applicable = """
                SELECT a.membership_id FROM organization_namespace_entitlement_approval a
                  JOIN organization_membership m ON m.id = a.membership_id AND m.authority_version = a.membership_authority_version
                  JOIN directory_connection c ON c.id = a.directory_connection_id AND c.authority_version = a.connection_authority_version
                 WHERE a.run_id = 'applied'
                """;
        assertThat(jdbc.queryForList(applicable, String.class)).containsExactly("current");
        jdbc.update("""
                UPDATE organization_membership SET display_name = 'Renamed', authority_version = authority_version + 1
                 WHERE organization_id = 'org'
                """);
        jdbc.update("""
                UPDATE directory_connection SET secret_hash = repeat('b', 64), secret_version = secret_version + 1,
                       authority_version = authority_version + 1 WHERE id = 'source'
                """);
        assertThat(jdbc.queryForList(applicable, String.class)).containsExactly("current");
        jdbc.update("UPDATE directory_connection SET status = 'SUSPENDED', authority_version = authority_version + 1 WHERE id = 'source'");
        jdbc.update("UPDATE directory_connection SET status = 'ACTIVE', authority_version = authority_version + 1 WHERE id = 'source'");
        jdbc.update("""
                UPDATE directory_connection SET secret_hash = repeat('c', 64), secret_version = secret_version + 1,
                       authority_version = authority_version + 1 WHERE id = 'source'
                """);
        assertThat(jdbc.queryForList(applicable, String.class)).isEmpty();
    }

    private void migrate(DriverManagerDataSource dataSource, String target) {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion(target)).load().migrate();
    }
}
