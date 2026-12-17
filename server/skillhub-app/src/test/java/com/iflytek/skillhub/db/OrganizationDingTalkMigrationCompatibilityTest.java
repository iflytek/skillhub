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
class OrganizationDingTalkMigrationCompatibilityTest {
    @Container
    private final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Test
    void upgradesV149DataAndKeepsOnlyProtocolExclusivityInV150() {
        var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        var flyway = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration");
        flyway.target("149").load().migrate();

        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES ('owner', 'Owner')");
        jdbc.update("INSERT INTO organization (id, slug, display_name, created_by) VALUES ('company', 'company', 'Company', 'owner')");
        jdbc.update("""
                INSERT INTO organization_membership (id, organization_id, user_id, status, source_type)
                VALUES ('member', 'company', 'owner', 'ACTIVE', 'MANUAL')
                """);

        connection(jdbc, "oidc", "oidc");
        jdbc.update("""
                INSERT INTO login_connection_revision
                  (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities,
                   typed_config, secret_binding_version)
                VALUES ('oidc-rev', 'oidc', 1, '1.0', 1, '["IDENTITY_ASSERTION"]',
                        '{"issuer":"https://idp.example.test","clientId":"skillhub"}'::jsonb, null)
                """);
        connection(jdbc, "ldap", "ldap");
        jdbc.update("""
                INSERT INTO login_connection_revision
                  (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities,
                   ldap_config, secret_binding_version)
                VALUES ('ldap-rev', 'ldap', 1, '1.0', 1, '["IDENTITY_ASSERTION"]',
                        '{"url":"ldaps://directory.example.test:636"}'::jsonb, null)
                """);
        connection(jdbc, "cas", "cas");
        jdbc.update("""
                INSERT INTO login_connection_revision
                  (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities,
                   cas_config, secret_binding_version)
                VALUES ('cas-rev', 'cas', 1, '1.0', 1, '["IDENTITY_ASSERTION"]', '{}'::jsonb, null)
                """);
        connection(jdbc, "saml", "saml");
        secret(jdbc, "saml");
        jdbc.update("""
                INSERT INTO login_connection_revision
                  (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities,
                   saml_config, secret_binding_version)
                VALUES ('saml-rev', 'saml', 1, '1.0', 1, '["IDENTITY_ASSERTION"]', '{}'::jsonb, 1)
                """);
        connection(jdbc, "feishu", "feishu");
        jdbc.update("""
                INSERT INTO login_connection_revision
                  (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities,
                   feishu_config, secret_binding_version)
                VALUES ('feishu-rev', 'feishu', 1, '1.0', 1, '["IDENTITY_ASSERTION"]', '{}'::jsonb, null)
                """);
        jdbc.update("""
                UPDATE login_connection SET active_revision_id = 'oidc-rev', last_tested_revision_id = 'oidc-rev',
                    status = 'ACTIVE' WHERE id = 'oidc'
                """);

        flyway.target("150").load().migrate();

        assertThat(jdbc.queryForObject("SELECT typed_config->>'issuer' FROM login_connection_revision WHERE id = 'oidc-rev'",
                String.class)).isEqualTo("https://idp.example.test");
        assertThat(jdbc.queryForObject("SELECT active_revision_id FROM login_connection WHERE id = 'oidc'",
                String.class)).isEqualTo("oidc-rev");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM login_connection_revision", Integer.class)).isEqualTo(5);

        String definition = jdbc.queryForObject("""
                SELECT pg_get_constraintdef(oid) FROM pg_constraint
                WHERE conname = 'ck_login_connection_revision_protocol_config'
                """, String.class);
        assertThat(definition).contains("num_nonnulls").contains("dingtalk_config")
                .doesNotContain("jsonb_typeof").doesNotContain("secret_binding_version");

        connection(jdbc, "dingtalk-ok", "dingtalk");
        connection(jdbc, "dingtalk-empty", "dingtalk");
        connection(jdbc, "dingtalk-multi", "dingtalk");
        var insert = """
                INSERT INTO login_connection_revision
                  (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities,
                   typed_config, ldap_config, cas_config, saml_config, feishu_config, dingtalk_config,
                   secret_binding_version)
                VALUES (?, ?, 1, '1.0', 1, '["IDENTITY_ASSERTION"]', ?::jsonb, ?::jsonb, ?::jsonb,
                        ?::jsonb, ?::jsonb, ?::jsonb, null)
                """;
        assertThat(jdbc.update(insert, "dingtalk-rev", "dingtalk-ok",
                null, null, null, null, null, "{}")).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update(insert, "empty-rev", "dingtalk-empty",
                null, null, null, null, null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, "multi-rev", "dingtalk-multi",
                "{}", null, null, null, null, "{}")).isInstanceOf(DataIntegrityViolationException.class);

        // Secret-binding and JSON shape rules moved to the application layer; V150's DB
        // constraint intentionally no longer rejects these combinations itself.
        connection(jdbc, "cas-bound", "cas");
        secret(jdbc, "cas-bound");
        assertThat(jdbc.update("""
                INSERT INTO login_connection_revision
                  (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities,
                   cas_config, secret_binding_version)
                VALUES ('cas-bound-rev', 'cas-bound', 1, '1.0', 1, '[]', '{}'::jsonb, 1)
                """)).isEqualTo(1);

        flyway.target("154").load().migrate();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM login_connection_revision WHERE id = 'dingtalk-rev'
                """, Integer.class)).isEqualTo(1);
        String finalDefinition = jdbc.queryForObject("""
                SELECT pg_get_constraintdef(oid) FROM pg_constraint
                WHERE conname = 'ck_login_connection_revision_protocol_config'
                """, String.class);
        assertThat(finalDefinition).contains("num_nonnulls").contains("dingtalk_config")
                .contains("workplace_config").contains("gateway_config")
                .doesNotContain("jsonb_typeof").doesNotContain("secret_binding_version");
        flyway.load().validate();
    }

    private void connection(JdbcTemplate jdbc, String id, String adapter) {
        jdbc.update("""
                INSERT INTO login_connection (id, public_handle, scope_type, organization_id, display_name, adapter_key)
                VALUES (?, ?, 'ORGANIZATION', 'company', ?, ?)
                """, id, "company-" + id, id, adapter);
    }

    private void secret(JdbcTemplate jdbc, String connection) {
        jdbc.update("""
                INSERT INTO login_connection_secret_version
                  (connection_id, binding_version, organization_id, purpose, status, key_id, nonce, ciphertext, created_by)
                VALUES (?, 1, 'company', 'fixture', 'AVAILABLE', 'fixture', ?, ?, 'owner')
                """, connection, new byte[12], new byte[17]);
    }
}
