package com.iflytek.skillhub.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.skillhub.support.PostgresTestImage;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class EnterpriseLdapConnectionUpgradeTest {
    @Container
    private final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Test
    void upgradeKeepsOidcConfigurationAndRequiresExactlyOneProtocolConfig() {
        var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        var flyway = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration");
        flyway.target("145").load().migrate();
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES ('upgrade-owner', 'Organization owner')");
        jdbc.update("""
                INSERT INTO organization (id, slug, display_name, created_by)
                VALUES ('upgrade-org', 'upgrade-org', 'Existing organization', 'upgrade-owner')
                """);
        jdbc.update("""
                INSERT INTO login_connection (id, public_handle, scope_type, organization_id, display_name, adapter_key)
                VALUES ('oidc-connection', 'upgrade-oidc', 'ORGANIZATION', 'upgrade-org', 'OIDC', 'oidc-standard')
                """);
        jdbc.update("""
                INSERT INTO login_connection_revision
                  (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities, typed_config)
                VALUES ('oidc-revision', 'oidc-connection', 1, '1.0', 1, '["IDENTITY_ASSERTION"]',
                  '{"issuer":"https://idp.example.test","clientId":"skillhub"}')
                """);
        jdbc.update("""
                UPDATE login_connection SET active_revision_id = 'oidc-revision', status = 'ACTIVE'
                WHERE id = 'oidc-connection'
                """);

        flyway.target("146").load().migrate();

        var old = jdbc.queryForMap("""
                SELECT status, active_revision_id, typed_config->>'issuer' AS issuer,
                       typed_config->>'clientId' AS client_id, ldap_config
                FROM login_connection JOIN login_connection_revision ON active_revision_id = login_connection_revision.id
                WHERE login_connection.id = 'oidc-connection'
                """);
        assertThat(old).containsEntry("status", "ACTIVE").containsEntry("active_revision_id", "oidc-revision")
                .containsEntry("issuer", "https://idp.example.test").containsEntry("client_id", "skillhub")
                .containsEntry("ldap_config", null);
        jdbc.update("""
                INSERT INTO login_connection (id, public_handle, scope_type, organization_id, display_name, adapter_key)
                VALUES ('ldap-connection', 'upgrade-ldap', 'ORGANIZATION', 'upgrade-org', 'Directory', 'ldap')
                """);
        var insert = """
                INSERT INTO login_connection_revision
                  (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities,
                   typed_config, ldap_config)
                VALUES ('ldap-revision', 'ldap-connection', 1, '1.0', 1, '["IDENTITY_ASSERTION"]', ?::jsonb, ?::jsonb)
                """;
        assertThatThrownBy(() -> jdbc.update(insert, null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, "{}", "{}" )).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update(insert, null, "{\"url\":\"ldaps://directory.example.test:636\"}")).isEqualTo(1);
    }
}
