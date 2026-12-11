package com.iflytek.skillhub.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.skillhub.support.PostgresTestImage;
import java.sql.Timestamp;
import java.time.Instant;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class OrganizationDomainDiscoveryMigrationTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Test
    void upgradingPreservesHistoricalOwnershipAndRequiresExplicitOptInAndRotation() {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(dataSource).target("143").load().migrate();
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES ('admin', 'Admin')");
        jdbc.update("INSERT INTO organization (id, slug, display_name, created_by) VALUES ('org', 'org', 'Example', 'admin')");
        Instant verifiedAt = Instant.parse("2026-03-17T06:05:04Z");
        jdbc.update("""
                INSERT INTO organization_domain (id, organization_id, domain, status, verification_method,
                                                 verification_token_hash, verified_at)
                VALUES ('pending', 'org', 'pending.example', 'PENDING', 'DNS_TXT', 'legacy-digest', null),
                       ('verified', 'org', 'verified.example', 'VERIFIED', 'DNS_TXT', null, ?),
                       ('disabled', 'org', 'disabled.example', 'DISABLED', 'DNS_TXT', null, ?)
                """, Timestamp.from(verifiedAt), Timestamp.from(verifiedAt));

        Flyway.configure().dataSource(dataSource).target("144").load().migrate();

        assertThat(jdbc.queryForList("""
                SELECT status FROM organization_domain WHERE NOT discovery_enabled AND challenge_expires_at IS NULL
                """, String.class)).containsExactlyInAnyOrder("PENDING", "VERIFIED", "DISABLED");
        assertThat(jdbc.queryForList("SELECT verified_at FROM organization_domain WHERE verified_at IS NOT NULL", Timestamp.class))
                .containsExactly(Timestamp.from(verifiedAt), Timestamp.from(verifiedAt));
        jdbc.update("""
                INSERT INTO organization_domain (id, organization_id, domain) VALUES ('new', 'org', 'new.example')
                """);
        assertThat(jdbc.queryForObject("SELECT discovery_enabled FROM organization_domain WHERE id = 'new'", Boolean.class))
                .isFalse();
        assertThatThrownBy(() -> jdbc.update("UPDATE organization_domain SET discovery_enabled = TRUE WHERE id = 'pending'"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
