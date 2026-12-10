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
class ScimGroupsMigrationTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Test
    void preservesP1DataAndConstrainsGroupsAndEdgesToTheirSource() {
        var dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        migrate(dataSource, "130");
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES ('scim-admin', 'SCIM admin')");
        jdbc.update("""
                INSERT INTO organization (id, slug, display_name, created_by)
                VALUES ('org-a', 'org-a', 'A', 'scim-admin'), ('org-b', 'org-b', 'B', 'scim-admin')
                """);
        jdbc.update("""
                INSERT INTO directory_connection (id, organization_id, status, secret_hash, token_hint, created_by)
                VALUES ('directory-a', 'org-a', 'ACTIVE', repeat('0', 64), 'fixture', 'scim-admin')
                """);
        jdbc.update("""
                INSERT INTO organization_membership (id, organization_id, status, source_type, source_id, source_user_name)
                VALUES ('user-a', 'org-a', 'PROVISIONED', 'DIRECTORY', 'directory-a:upstream-user', 'p1-user'),
                       ('user-b', 'org-b', 'PROVISIONED', 'DIRECTORY', 'outside:upstream-user', 'other-user')
                """);

        migrate(dataSource, "136");

        assertThat(jdbc.queryForObject("SELECT status FROM directory_connection WHERE id = 'directory-a'",
                String.class)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT source_user_name FROM organization_membership WHERE id = 'user-a'",
                String.class)).isEqualTo("p1-user");
        insertGroup(jdbc, "group-a", "org-a", "team");
        assertThatThrownBy(() -> insertGroup(jdbc, "duplicate", "org-a", "team"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertGroup(jdbc, "wrong-tenant", "org-b", "team"))
                .isInstanceOf(DataIntegrityViolationException.class);
        insertEdge(jdbc, "user-a");
        assertThatThrownBy(() -> insertEdge(jdbc, "user-a")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertEdge(jdbc, "user-b")).isInstanceOf(DataIntegrityViolationException.class);
    }

    private void insertGroup(JdbcTemplate jdbc, String id, String organization, String externalId) {
        jdbc.update("""
                INSERT INTO directory_group
                    (id, organization_id, directory_connection_id, external_id, display_name, created_at, updated_at)
                VALUES (?, ?, 'directory-a', ?, 'Team', now(), now())
                """, id, organization, externalId);
    }

    private void insertEdge(JdbcTemplate jdbc, String member) {
        jdbc.update("""
                INSERT INTO directory_group_member (organization_id, directory_connection_id, group_id, membership_id)
                VALUES ('org-a', 'directory-a', 'group-a', ?)
                """, member);
    }

    private void migrate(DriverManagerDataSource dataSource, String target) {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion(target)).load().migrate();
    }
}
