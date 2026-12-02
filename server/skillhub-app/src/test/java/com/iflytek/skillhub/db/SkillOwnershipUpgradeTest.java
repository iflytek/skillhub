package com.iflytek.skillhub.db;

import com.iflytek.skillhub.support.PostgresTestImage;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Populated-database upgrade for delivery 2a/2b (REQ-OM-01, REQ-DEP-03, REQ-DEP-10).
 *
 * <p>Existing rows stay user-owned with their current owner: the migrations add the ownership
 * columns and the request/revision columns without converting, renaming or renumbering anything,
 * and every row created before the migrations stays readable under the new constraints.
 */
@Testcontainers
class SkillOwnershipUpgradeTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Test
    void populatedDatabaseKeepsExistingSkillsUserOwnedAndGainsTheOwnershipColumns() {
        DriverManagerDataSource source =
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        migrate(source, "130");
        JdbcTemplate jdbc = new JdbcTemplate(source);

        jdbc.update("INSERT INTO user_account(id, display_name) VALUES ('legacy-owner', 'Legacy Owner')");
        long namespace = jdbc.queryForObject(
                "INSERT INTO namespace(slug, display_name, type) VALUES ('legacy-team', 'Legacy Team', 'TEAM') RETURNING id",
                Long.class);
        long skill = jdbc.queryForObject(
                "INSERT INTO skill(namespace_id, slug, display_name, owner_id, visibility, status) "
                        + "VALUES (?, 'legacy-skill', 'Legacy Skill', 'legacy-owner', 'PRIVATE', 'ACTIVE') RETURNING id",
                Long.class, namespace);
        long version = jdbc.queryForObject(
                "INSERT INTO skill_version(skill_id, version, status) VALUES (?, '1.0.0', 'PUBLISHED') RETURNING id",
                Long.class, skill);
        jdbc.update("UPDATE skill SET latest_version_id = ? WHERE id = ?", version, skill);
        long review = jdbc.queryForObject(
                "INSERT INTO review_task(skill_id, skill_version_id, skill_version, namespace_id, status, submitted_by) "
                        + "VALUES (?, ?, '1.0.0', ?, 'PENDING', 'legacy-owner') RETURNING id",
                Long.class, skill, version, namespace);
        long promotion = jdbc.queryForObject(
                "INSERT INTO promotion_request(source_skill_id, source_version_id, target_namespace_id, submitted_by) "
                        + "VALUES (?, ?, ?, 'legacy-owner') RETURNING id",
                Long.class, skill, version, namespace);

        migrate(source, "134");

        // The existing Skill is untouched: same owner, user ownership, revision zero, same version link.
        assertThat(jdbc.queryForObject(
                "SELECT ownership_type FROM skill WHERE id = ?", String.class, skill)).isEqualTo("USER");
        assertThat(jdbc.queryForObject(
                "SELECT owner_id FROM skill WHERE id = ?", String.class, skill)).isEqualTo("legacy-owner");
        assertThat(jdbc.queryForObject(
                "SELECT maintainer_id FROM skill WHERE id = ?", String.class, skill)).isNull();
        assertThat(jdbc.queryForObject(
                "SELECT ownership_revision FROM skill WHERE id = ?", Integer.class, skill)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT latest_version_id FROM skill WHERE id = ?", Long.class, skill)).isEqualTo(version);

        // Applications submitted before the migration keep a null snapshot and stay decidable.
        assertThat(jdbc.queryForObject(
                "SELECT ownership_revision FROM review_task WHERE id = ?", Integer.class, review)).isNull();
        assertThat(jdbc.queryForObject(
                "SELECT ownership_revision FROM promotion_request WHERE id = ?", Integer.class, promotion)).isNull();

        // The new tables exist and accept a request against the untouched Skill.
        long request = jdbc.queryForObject(
                "INSERT INTO skill_handover_request(skill_id, namespace_id, kind, from_ownership_type, "
                        + "from_owner_id, from_ownership_revision, to_user_id, initiated_by, status, expires_at) "
                        + "VALUES (?, ?, 'TRANSFER', 'USER', 'legacy-owner', 0, 'legacy-owner', 'legacy-owner', "
                        + "'PENDING', now() + INTERVAL '1 day') RETURNING id",
                Long.class, skill, namespace);
        assertThat(request).isPositive();

        // The shape constraint rejects a user-owned Skill with no owner.
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> jdbc.update("UPDATE skill SET owner_id = NULL WHERE id = ?", skill))
                .hasMessageContaining("skill_ownership_shape");
    }

    private void migrate(DriverManagerDataSource source, String version) {
        Flyway.configure()
                .dataSource(source)
                .locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion(version))
                .load()
                .migrate();
    }
}
