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
class EnterpriseCasConnectionUpgradeTest {
    @Container
    private final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Test
    void upgradePreservesOidcAndLdapAndRequiresOneProtocolConfigWithoutCasCredentials() {
        var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        var flyway = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration");
        flyway.target("146").load().migrate();
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES ('upgrade-owner', 'Organization owner')");
        jdbc.update("""
                INSERT INTO organization (id, slug, display_name, created_by)
                VALUES ('upgrade-org', 'upgrade-org', 'Existing organization', 'upgrade-owner')
                """);
        jdbc.update("""
                INSERT INTO organization_membership (id, organization_id, user_id, status, source_type)
                VALUES ('upgrade-member', 'upgrade-org', 'upgrade-owner', 'ACTIVE', 'MANUAL')
                """);
        insertConnection(jdbc, "oidc", "oidc-standard");
        insertConnection(jdbc, "ldap", "ldap");
        insertSecretFixture(jdbc, "oidc");
        insertSecretFixture(jdbc, "ldap");
        String oidc = """
                {"issuer":"https://idp.example.test","clientId":"skillhub"}
                """;
        String ldap = """
                {"authority":"directory","url":"ldaps://directory.example.test:636","directoryType":"OPENLDAP",
                 "baseDn":"dc=example,dc=test","loginAttribute":"uid","bindDn":"cn=reader,dc=example,dc=test"}
                """;
        insertPriorRevision(jdbc, "oidc", 1, oidc, null);
        insertPriorRevision(jdbc, "ldap", 1, null, ldap);
        recordExistingLogin(jdbc, "oidc", "https://idp.example.test", "oidc", 'a');
        recordExistingLogin(jdbc, "ldap", "urn:skillhub:ldap:directory", "ldap_entry_uuid", 'b');

        flyway.target("147").load().migrate();

        assertExistingLogin(jdbc, "oidc", "https://idp.example.test");
        assertExistingLogin(jdbc, "ldap", "urn:skillhub:ldap:directory");
        // V146-shaped readers and writers still work for the previous protocols after the schema upgrade.
        assertThat(insertPriorRevision(jdbc, "oidc", 2, oidc, null)).isEqualTo(1);
        assertThat(insertPriorRevision(jdbc, "ldap", 2, null, ldap)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM login_connection WHERE adapter_key = 'cas'", Integer.class))
                .isZero();

        insertConnection(jdbc, "cas", "cas");
        var insert = """
                INSERT INTO login_connection_revision
                  (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities,
                   typed_config, ldap_config, cas_config, secret_binding_version)
                VALUES ('cas-revision', 'cas-connection', 1, '1.0', 1, '["IDENTITY_ASSERTION"]',
                        ?::jsonb, ?::jsonb, ?::jsonb, ?)
                """;
        var cas = """
                {"authority":"directory","serverUrl":"https://cas.example.test/app","version":"CAS_3_0",
                 "subjectAttribute":"employeeId"}
                """;
        assertThatThrownBy(() -> jdbc.update(insert, null, null, null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, oidc, null, cas, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, null, ldap, cas, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, null, null, "[]", null))
                .isInstanceOf(DataIntegrityViolationException.class);
        insertSecretFixture(jdbc, "cas");
        assertThatThrownBy(() -> jdbc.update(insert, null, null, cas, 1L))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update(insert, null, null, cas, null)).isEqualTo(1);
        var newConnection = jdbc.queryForMap("""
                SELECT status, active_revision_id, cas_revoked_at, cas_config->>'subjectAttribute' AS subject_attribute
                FROM login_connection c JOIN login_connection_revision r ON r.connection_id = c.id
                WHERE c.id = 'cas-connection'
                """);
        assertThat(newConnection).containsEntry("status", "DRAFT").containsEntry("active_revision_id", null)
                .containsEntry("cas_revoked_at", null).containsEntry("subject_attribute", "employeeId");

        flyway.target("148").load().migrate();

        assertExistingLogin(jdbc, "oidc", "https://idp.example.test");
        assertExistingLogin(jdbc, "ldap", "urn:skillhub:ldap:directory");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM identity_session_origin WHERE cas_connection_revoked_at IS NULL
                """, Integer.class)).isEqualTo(2);

        flyway.target("149").load().migrate();

        assertExistingLogin(jdbc, "oidc", "https://idp.example.test");
        assertExistingLogin(jdbc, "ldap", "urn:skillhub:ldap:directory");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM identity_session_origin WHERE login_connection_revision_id IS NULL
                """, Integer.class)).isEqualTo(2);
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE identity_session_origin SET login_connection_revision_id = 'cas-revision' WHERE id = 'oidc-session'
                """)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update("""
                UPDATE identity_session_origin SET login_connection_revision_id = 'oidc-revision-1' WHERE id = 'oidc-session'
                """)).isEqualTo(1);
    }

    private static void insertConnection(JdbcTemplate jdbc, String protocol, String adapter) {
        jdbc.update("""
                INSERT INTO login_connection (id, public_handle, scope_type, organization_id, display_name, adapter_key)
                VALUES (?, ?, 'ORGANIZATION', 'upgrade-org', ?, ?)
                """, protocol + "-connection", "upgrade-" + protocol, protocol, adapter);
    }

    private static void insertSecretFixture(JdbcTemplate jdbc, String protocol) {
        jdbc.update("""
                INSERT INTO login_connection_secret_version
                  (connection_id, binding_version, organization_id, purpose, status, key_id, nonce, ciphertext, created_by)
                VALUES (?, 1, 'upgrade-org', 'fixture', 'ACTIVE', 'fixture',
                        decode(repeat('00', 12), 'hex'), decode(repeat('00', 17), 'hex'), 'upgrade-owner')
                """, protocol + "-connection");
    }

    private static int insertPriorRevision(JdbcTemplate jdbc, String protocol, int revision, String oidc, String ldap) {
        return jdbc.update("""
                INSERT INTO login_connection_revision
                  (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities,
                   typed_config, ldap_config, secret_binding_version)
                VALUES (?, ?, ?, '1.0', 1, '["IDENTITY_ASSERTION"]', ?::jsonb, ?::jsonb, 1)
                """, protocol + "-revision-" + revision, protocol + "-connection", revision, oidc, ldap);
    }

    private static void recordExistingLogin(JdbcTemplate jdbc, String protocol, String issuer, String subjectType, char hash) {
        String connectionId = protocol + "-connection";
        String revisionId = protocol + "-revision-1";
        String identityId = protocol + "-identity";
        jdbc.update("""
                UPDATE login_connection SET active_revision_id = ?, last_tested_revision_id = ?, status = 'ACTIVE'
                WHERE id = ?
                """, revisionId, revisionId, connectionId);
        jdbc.update("""
                INSERT INTO external_identity
                  (id, organization_id, connection_id, issuer, subject_type, subject_value, user_id)
                VALUES (?, 'upgrade-org', ?, ?, ?, 'Existing employee', 'upgrade-owner')
                """, identityId, connectionId, issuer, subjectType);
        jdbc.update("""
                INSERT INTO identity_session_origin
                  (id, session_key_hash, user_id, organization_id, membership_id, login_connection_id,
                   external_identity_id, authenticated_at, assurance, organization_authority_version,
                   membership_authority_version)
                VALUES (?, ?, 'upgrade-owner', 'upgrade-org', 'upgrade-member', ?, ?, CURRENT_TIMESTAMP, ?, 0, 0)
                """, protocol + "-session", String.valueOf(hash).repeat(64), connectionId, identityId, protocol);
    }

    private static void assertExistingLogin(JdbcTemplate jdbc, String protocol, String issuer) {
        var existing = jdbc.queryForMap("""
                SELECT c.status, c.active_revision_id, c.last_tested_revision_id, c.cas_revoked_at,
                       r.typed_config->>'clientId' AS oidc_client,
                       r.ldap_config->>'url' AS ldap_url, r.cas_config, r.secret_binding_version,
                       e.issuer, e.subject_value, s.revoked_at
                FROM login_connection c
                JOIN login_connection_revision r ON r.id = c.active_revision_id
                JOIN external_identity e ON e.connection_id = c.id
                JOIN identity_session_origin s ON s.external_identity_id = e.id AND s.login_connection_id = c.id
                WHERE c.id = ?
                """, protocol + "-connection");
        assertThat(existing).containsEntry("status", "ACTIVE")
                .containsEntry("active_revision_id", protocol + "-revision-1")
                .containsEntry("last_tested_revision_id", protocol + "-revision-1")
                .containsEntry("oidc_client", "oidc".equals(protocol) ? "skillhub" : null)
                .containsEntry("ldap_url", "ldap".equals(protocol) ? "ldaps://directory.example.test:636" : null)
                .containsEntry("secret_binding_version", 1L)
                .containsEntry("issuer", issuer).containsEntry("subject_value", "Existing employee")
                .containsEntry("cas_config", null).containsEntry("cas_revoked_at", null).containsEntry("revoked_at", null);
    }
}
