package com.iflytek.skillhub.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.iflytek.skillhub.support.PostgresTestImage;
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
                .target(MigrationVersion.fromVersion("142")).load().migrate();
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
}
