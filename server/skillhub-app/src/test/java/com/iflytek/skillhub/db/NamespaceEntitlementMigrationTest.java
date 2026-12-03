package com.iflytek.skillhub.db;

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
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Test
    void constrainsMappingsGrantsAndRunsToTheirOwningTenant() {
        var dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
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

    private void migrate(DriverManagerDataSource dataSource, String target) {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion(target)).load().migrate();
    }
}
