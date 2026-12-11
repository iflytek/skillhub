package com.iflytek.skillhub.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.skillhub.auth.connection.saml.SamlProtocolClient;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.repository.SamlCertificateRevocationRepository;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.time.Clock;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Upgrades a v0.2.30 (V139) database to the final enterprise-login schema in one
 * step and checks that every protocol revision constraint and the SAML
 * revocation read model hold on the migrated database.
 */
@Testcontainers
class EnterpriseIdentityUpgradeTest {
    @Container
    private final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Test
    void upgradingKeepsExistingSessionsAndConstrainsEveryProtocolRevision() {
        var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        var migrations = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration");
        // State right after the released v0.2.30 schema plus the session provenance step.
        migrations.target("142").load().migrate();
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES ('owner', 'Owner')");
        jdbc.update("INSERT INTO organization (id, slug, display_name, created_by) VALUES ('company', 'company', 'Company', 'owner')");
        jdbc.update("""
                INSERT INTO organization_membership (id, organization_id, user_id, status, source_type)
                VALUES ('member', 'company', 'owner', 'ACTIVE', 'MANUAL')
                """);
        connection(jdbc, "oidc", "oidc-standard");
        jdbc.update("""
                INSERT INTO login_connection_secret_version
                  (connection_id, binding_version, organization_id, purpose, status, key_id, nonce, ciphertext, created_by)
                VALUES ('oidc', 1, 'company', 'fixture', 'ACTIVE', 'fixture',
                        decode(repeat('00', 12), 'hex'), decode(repeat('00', 17), 'hex'), 'owner')
                """);
        String oidc = """
                {"issuer":"https://idp.example.test","clientId":"skillhub"}
                """;
        jdbc.update("""
                INSERT INTO login_connection_revision
                  (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities,
                   typed_config, secret_binding_version)
                VALUES ('oidc-rev', 'oidc', 1, '1.0', 1, '["IDENTITY_ASSERTION"]', ?::jsonb, 1)
                """, oidc);
        jdbc.update("""
                UPDATE login_connection SET active_revision_id = 'oidc-rev', last_tested_revision_id = 'oidc-rev',
                    status = 'ACTIVE' WHERE id = 'oidc'
                """);
        jdbc.update("""
                INSERT INTO external_identity
                  (id, organization_id, connection_id, issuer, subject_type, subject_value, user_id)
                VALUES ('oidc-identity', 'company', 'oidc', 'https://idp.example.test', 'oidc', 'subject-1', 'owner')
                """);
        jdbc.update("""
                INSERT INTO identity_session_origin
                  (id, session_key_hash, user_id, organization_id, membership_id, login_connection_id,
                   external_identity_id, authenticated_at, assurance, organization_authority_version,
                   membership_authority_version)
                VALUES ('existing-session', ?, 'owner', 'company', 'member', 'oidc', 'oidc-identity',
                        CURRENT_TIMESTAMP, 'oidc', 0, 0)
                """, "a".repeat(64));

        migrations.target("144").load().migrate();

        var preserved = jdbc.queryForMap("""
                SELECT c.status, c.active_revision_id, c.cas_revoked_at, c.saml_revoked_at,
                       r.typed_config->>'issuer' AS issuer, r.secret_binding_version,
                       s.cas_connection_revoked_at, s.saml_connection_revoked_at, s.login_connection_revision_id
                FROM login_connection c
                JOIN login_connection_revision r ON r.id = c.active_revision_id
                JOIN identity_session_origin s ON s.login_connection_id = c.id
                WHERE c.id = 'oidc'
                """);
        assertThat(preserved).containsEntry("status", "ACTIVE").containsEntry("active_revision_id", "oidc-rev")
                .containsEntry("issuer", "https://idp.example.test").containsEntry("secret_binding_version", 1L)
                .containsEntry("cas_revoked_at", null).containsEntry("saml_revoked_at", null)
                .containsEntry("cas_connection_revoked_at", null)
                .containsEntry("saml_connection_revoked_at", null)
                .containsEntry("login_connection_revision_id", null);

        var insert = """
                INSERT INTO login_connection_revision
                  (id, connection_id, revision, adapter_contract_version, config_schema_version, capabilities,
                   typed_config, ldap_config, cas_config, saml_config, feishu_config, secret_binding_version)
                VALUES (?, ?, 1, '1.0', 1, '[]', ?::jsonb, ?::jsonb, ?::jsonb, ?::jsonb, ?::jsonb, ?)
                """;
        connection(jdbc, "ldap", "ldap");
        assertThatThrownBy(() -> jdbc.update(insert, "ldap-rev", "ldap", null, null, null, null, null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, "ldap-rev", "ldap", "{}", "{}", null, null, null, 1))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, "ldap-rev", "ldap", null, "[]", null, null, null, 1))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update(insert, "ldap-rev", "ldap", null,
                "{\"url\":\"ldaps://directory.example.test:636\"}", null, null, null, null)).isEqualTo(1);

        connection(jdbc, "cas", "cas");
        var cas = """
                {"authority":"directory","serverUrl":"https://cas.example.test/app","version":"CAS_3_0",
                 "subjectAttribute":"employeeId"}
                """;
        assertThatThrownBy(() -> jdbc.update(insert, "cas-rev", "cas", null, null, cas, null, null, 1))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update(insert, "cas-rev", "cas", null, null, cas, null, null, null)).isEqualTo(1);

        connection(jdbc, "saml", "saml");
        assertThatThrownBy(() -> jdbc.update(insert, "saml-rev", "saml", null, null, null, "{}", null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        secret(jdbc, "saml");
        assertThat(jdbc.update(insert, "saml-rev", "saml", null, null, null, "{}", null, 1)).isEqualTo(1);

        connection(jdbc, "feishu", "feishu");
        assertThatThrownBy(() -> jdbc.update(insert, "feishu-rev", "feishu", null, null, cas, null, "{}", null))
                .isInstanceOf(DataIntegrityViolationException.class);
        // A Feishu draft may be saved before its app secret is recorded.
        assertThat(jdbc.update(insert, "feishu-rev", "feishu", null, null, null, null, "{}", null)).isEqualTo(1);
        connection(jdbc, "feishu-bound", "feishu");
        secret(jdbc, "feishu-bound");
        assertThat(jdbc.update(insert, "feishu-bound-rev", "feishu-bound", null, null, null, null, "{}", 1)).isEqualTo(1);

        jdbc.update("""
                INSERT INTO saml_certificate_revocation (organization_id, connection_id, fingerprint, public_key_sha256, revoked_by, revoked_at)
                VALUES ('company', 'saml', 'sp-fingerprint', ?, 'owner', now())
                """, "A".repeat(64));
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO saml_certificate_revocation (organization_id, connection_id, fingerprint, revoked_by, revoked_at)
                VALUES ('other-company', 'saml', 'foreign', 'owner', now())
                """)).isInstanceOf(DataIntegrityViolationException.class);
        // A certificate without a resolvable public key stays quarantined: the row is
        // accepted with a NULL pin and strict reads reject the connection.
        connection(jdbc, "legacy", "saml");
        jdbc.update("""
                INSERT INTO saml_certificate_revocation (organization_id, connection_id, fingerprint, revoked_by, revoked_at)
                VALUES ('company', 'legacy', 'unknown-cert', 'owner', now())
                """);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO saml_certificate_revocation (organization_id, connection_id, fingerprint, public_key_sha256, revoked_by, revoked_at)
                VALUES ('company', 'saml', 'bad-key', 'not-a-sha256', 'owner', now())
                """)).isInstanceOf(DataIntegrityViolationException.class);

        var protocol = new SamlProtocolClient(Clock.systemUTC());
        var sp = protocol.describeCertificate(protocol.generateSigningKey().certificate());
        var idp = protocol.describeCertificate(protocol.generateSigningKey().certificate());
        jdbc.update("""
                UPDATE login_connection_revision SET saml_config = jsonb_build_object(
                    'spCertificate', ?::text, 'idpCertificates', jsonb_build_array(?::text)) WHERE id = 'saml-rev'
                """, sp.base64Der(), idp.base64Der());
        jdbc.update("""
                UPDATE login_connection SET active_revision_id = 'saml-rev', last_tested_revision_id = 'saml-rev', status = 'ACTIVE'
                WHERE id = 'saml'
                """);
        assertThat(jdbc.queryForObject("""
                SELECT fingerprint FROM saml_revision_signing_certificate WHERE connection_id = 'saml' AND der = ?
                """, String.class, sp.base64Der())).isEqualTo(sp.fingerprint());

        var revocations = new SamlCertificateRevocationRepository(jdbc);
        assertThat(revocations.revokedPublicKeys("company", "saml", true))
                .containsExactlyInAnyOrder("A".repeat(64));
        assertThatThrownBy(() -> revocations.revokedPublicKeys("company", "legacy", true))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessage("error.loginConnection.saml.unresolvedRevocation");
        assertThat(revocations.revokedPublicKeys("company", "legacy", false)).isEmpty();
        jdbc.update("""
                INSERT INTO saml_certificate_revocation (organization_id, connection_id, fingerprint, public_key_sha256, revoked_by, revoked_at)
                VALUES ('company', 'saml', ?, ?, 'owner', now())
                """, idp.fingerprint(), idp.publicKeyFingerprint());
        jdbc.update("""
                INSERT INTO saml_certificate_revocation (organization_id, connection_id, fingerprint, public_key_sha256, revoked_by, revoked_at)
                VALUES ('company', 'saml', ?, ?, 'owner', now())
                """, sp.fingerprint(), sp.publicKeyFingerprint());
        assertThat(revocations.revokedPublicKeys("company", "saml", true))
                .containsExactlyInAnyOrder("A".repeat(64), sp.publicKeyFingerprint(), idp.publicKeyFingerprint());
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
