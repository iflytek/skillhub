package com.iflytek.skillhub.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.skillhub.support.PostgresTestImage;
import java.sql.SQLException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
class SamlOriginalAccountQueryRepositoryTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Test
    void originalBindingRemainsTenantScopedAndLockedThroughFinalConfirmation() {
        var db = dataSource();
        Flyway.configure().dataSource(db).locations("classpath:db/migration").load().migrate();
        var jdbc = new JdbcTemplate(db);
        String hash = "a".repeat(64);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES ('employee', 'Employee')");
        jdbc.update("INSERT INTO organization (id, slug, display_name, created_by) VALUES ('org', 'example', 'Example', 'employee')");
        jdbc.update("""
                INSERT INTO organization_membership (id, organization_id, user_id, status, source_type)
                VALUES ('member', 'org', 'employee', 'ACTIVE', 'MANUAL')
                """);
        jdbc.update("""
                INSERT INTO login_connection (id, public_handle, scope_type, organization_id, display_name, adapter_key)
                VALUES ('source', 'source-handle', 'ORGANIZATION', 'org', 'Company OIDC', 'oidc-standard')
                """);
        jdbc.update("""
                INSERT INTO login_connection_revision
                    (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities, typed_config)
                VALUES ('revision', 'source', 1, '1.0', 1, '["IDENTITY_ASSERTION"]',
                        '{"issuer":"https://idp.example.test","clientId":"client"}')
                """);
        jdbc.update("UPDATE login_connection SET active_revision_id = 'revision', status = 'ACTIVE' WHERE id = 'source'");
        jdbc.update("""
                INSERT INTO external_identity (id, organization_id, connection_id, issuer, subject_type, subject_value, user_id)
                VALUES ('identity', 'org', 'source', 'https://idp.example.test', 'oidc', 'Employee 42', 'employee')
                """);
        var query = new SamlOriginalAccountQueryRepository(jdbc);
        var member = query.activeMember("org", "employee").orElseThrow();
        jdbc.update("""
                INSERT INTO identity_session_origin (id, session_key_hash, user_id, organization_id, membership_id,
                    login_connection_id, login_connection_revision_id, external_identity_id, authenticated_at, assurance,
                    organization_authority_version, membership_authority_version)
                VALUES ('session', ?, 'employee', 'org', 'member', 'source', 'revision', 'identity', CURRENT_TIMESTAMP,
                    'oidc.id_token', ?, ?)
                """, hash, member.organizationVersion(), member.version());

        var authority = query.currentOidc(hash, "org", "employee", member).orElseThrow();
        assertThat(authority.subject()).isEqualTo("Employee 42");
        assertThat(authority.issuer()).isEqualTo("https://idp.example.test");
        assertThat(authority.source().identityId()).isEqualTo("identity");
        assertThat(query.currentOidc(hash, "other", "employee", member)).isEmpty();
        assertThat(query.currentOidc(hash, "org", "other", member)).isEmpty();
        assertThat(query.currentOidc("b".repeat(64), "org", "employee", member)).isEmpty();

        var competing = new JdbcTemplate(dataSource());
        new TransactionTemplate(new DataSourceTransactionManager(db)).executeWithoutResult(tx -> {
            assertThat(query.currentOidc(hash, "org", "employee", member)).contains(authority);
            assertThatThrownBy(() -> competing.queryForObject(
                    "SELECT id FROM external_identity WHERE id = 'identity' FOR UPDATE NOWAIT", String.class))
                    .rootCause().isInstanceOfSatisfying(SQLException.class, failure -> assertThat(failure.getSQLState()).isEqualTo("55P03"));
        });
        jdbc.update("UPDATE login_connection SET status = 'SUSPENDED', version = version + 1 WHERE id = 'source'");
        assertThat(query.currentOidc(hash, "org", "employee", member)).isEmpty();
        jdbc.update("UPDATE login_connection SET status = 'ACTIVE', version = version + 1 WHERE id = 'source'");
        assertThat(query.currentOidc(hash, "org", "employee", member).orElseThrow().source()).isNotEqualTo(authority.source());
        jdbc.update("UPDATE external_identity SET status = 'REVOKED' WHERE id = 'identity'");
        assertThat(query.currentOidc(hash, "org", "employee", member)).isEmpty();
        jdbc.update("UPDATE organization_membership SET status = 'SUSPENDED' WHERE id = 'member'");
        assertThat(query.activeMember("org", "employee")).isEmpty();
    }

    private static DriverManagerDataSource dataSource() {
        return new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }
}
