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
class OrganizationFeishuMigrationTest {
    @Container
    private final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Test
    void addingFeishuConfigurationKeepsExistingRevisionsAndRequiresABoundSecret() {
        var source = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        var migrations = Flyway.configure().dataSource(source).locations("classpath:db/migration");
        migrations.target("152").load().migrate();
        var jdbc = new JdbcTemplate(source);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES ('owner', 'Owner')");
        jdbc.update("INSERT INTO organization (id, slug, display_name, created_by) VALUES ('company', 'company', 'Company', 'owner')");
        connection(jdbc, "oidc-standard");
        connection(jdbc, "feishu");
        jdbc.update("""
                INSERT INTO login_connection_revision(id, connection_id, revision, adapter_contract_version,
                    config_schema_version, capabilities, typed_config)
                VALUES ('oidc-rev', 'oidc-standard', 1, '1.0', 1, '[]', '{}'::jsonb)
                """);
        jdbc.update("""
                INSERT INTO login_connection_secret_version(connection_id, binding_version, organization_id, purpose,
                    status, key_id, nonce, ciphertext, created_by)
                VALUES ('feishu', 1, 'company', 'feishu-app-secret', 'AVAILABLE', 'test', ?, ?, 'owner')
                """, new byte[12], new byte[17]);

        migrations.target("153").load().migrate();

        assertThat(jdbc.queryForObject(
                "SELECT typed_config IS NOT NULL FROM login_connection_revision WHERE id = 'oidc-rev'", Boolean.class))
                .isTrue();

        var insert = """
                INSERT INTO login_connection_revision(id, connection_id, revision, adapter_contract_version,
                    config_schema_version, capabilities, feishu_config, cas_config, secret_binding_version)
                VALUES ('feishu-rev', 'feishu', 1, '1.0', 1, '[]', ?::jsonb, ?::jsonb, ?)
                """;
        assertThatThrownBy(() -> jdbc.update(insert, "{}", null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, "{}", "{}", 1))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update(insert, "{\"appId\":\"cli_ab832b52a9389c17\"}", null, 1)).isEqualTo(1);

        migrations.target("154").load().migrate();
        assertThat(jdbc.update("""
                INSERT INTO login_connection_revision(id, connection_id, revision, adapter_contract_version,
                    config_schema_version, capabilities, feishu_config, secret_binding_version)
                VALUES ('feishu-draft', 'feishu', 2, '1.0', 1, '[]', ?::jsonb, null)
                """, "{\"appId\":\"cli_ab832b52a9389c17\"}")).isEqualTo(1);
    }

    private void connection(JdbcTemplate jdbc, String key) {
        jdbc.update("""
                INSERT INTO login_connection(id, public_handle, scope_type, organization_id, display_name, adapter_key)
                VALUES (?, ?, 'ORGANIZATION', 'company', ?, ?)
                """, key, "company-" + key, key, key);
    }
}
