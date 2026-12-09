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

@Testcontainers
class OrganizationSamlMigrationTest {
    @Container
    private final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(PostgresTestImage.name());

    @Test
    void upgradingActiveOidcLdapAndCasPreservesTheirRevisionsAndConstrainsNewSamlCredentials() {
        var source = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        var migrations = Flyway.configure().dataSource(source).locations("classpath:db/migration");
        migrations.target("150").load().migrate();
        var jdbc = new JdbcTemplate(source);
        jdbc.update("INSERT INTO user_account (id, display_name) VALUES ('owner', 'Owner')");
        jdbc.update("INSERT INTO organization (id, slug, display_name, created_by) VALUES ('company', 'company', 'Company', 'owner')");
        for (String key : new String[]{"oidc-standard", "ldap", "cas"}) {
            connection(jdbc, key);
            jdbc.update("""
                    INSERT INTO login_connection_revision(id, connection_id, revision, adapter_contract_version,
                        config_schema_version, capabilities, typed_config, ldap_config, cas_config)
                    VALUES (?, ?, 1, '1.0', 1, '[]', ?::jsonb, ?::jsonb, ?::jsonb)
                    """, key + "-rev", key, key.equals("oidc-standard") ? "{}" : null,
                    key.equals("ldap") ? "{}" : null, key.equals("cas") ? "{}" : null);
            jdbc.update("UPDATE login_connection SET active_revision_id = ?, last_tested_revision_id = ?, status = 'ACTIVE' WHERE id = ?",
                    key + "-rev", key + "-rev", key);
        }
        migrations.target("151").load().migrate();
        assertThat(jdbc.queryForList("""
                SELECT c.id FROM login_connection c JOIN login_connection_revision r ON r.id = c.active_revision_id
                WHERE c.organization_id = 'company' AND c.status = 'ACTIVE' AND c.active_revision_id = c.last_tested_revision_id
                  AND c.saml_revoked_at IS NULL AND r.saml_config IS NULL
                """, String.class)).containsExactlyInAnyOrder("oidc-standard", "ldap", "cas");
        connection(jdbc, "saml");
        var insert = """
                INSERT INTO login_connection_revision(id, connection_id, revision, adapter_contract_version,
                    config_schema_version, capabilities, saml_config, cas_config, secret_binding_version)
                VALUES ('saml-rev', 'saml', 1, '1.0', 1, '[]', '{}'::jsonb, ?::jsonb, ?)
                """;
        assertThatThrownBy(() -> jdbc.update(insert, null, null)).isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("""
                INSERT INTO login_connection_secret_version (connection_id, binding_version, organization_id, purpose,
                    status, key_id, nonce, ciphertext, created_by)
                VALUES ('saml', 1, 'company', 'saml-request-signing-key', 'AVAILABLE', 'test', ?, ?, 'owner')
                """, new byte[12], new byte[17]);
        assertThatThrownBy(() -> jdbc.update(insert, "{}", 1)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update(insert, null, 1)).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO saml_certificate_revocation (organization_id, connection_id, fingerprint, revoked_by, revoked_at)
                VALUES ('other-company', 'saml', 'fingerprint', 'owner', now())
                """)).isInstanceOf(DataIntegrityViolationException.class);

        var protocol = new SamlProtocolClient(Clock.systemUTC());
        var sp = protocol.describeCertificate(protocol.generateSigningKey().certificate());
        var idp = protocol.describeCertificate(protocol.generateSigningKey().certificate());
        jdbc.update("""
                UPDATE login_connection_revision SET saml_config = jsonb_build_object(
                    'spCertificate', ?::text, 'idpCertificates', jsonb_build_array(?::text)) WHERE id = 'saml-rev'
                """, sp.base64Der(), idp.base64Der());
        jdbc.update("""
                UPDATE login_connection SET active_revision_id = 'saml-rev', last_tested_revision_id = 'saml-rev',
                    status = 'ACTIVE', saml_revoked_at = '2025-01-02T00:00:00Z' WHERE id = 'saml'
                """);
        connection(jdbc, "legacy-unknown");
        String unknown = "F".repeat(64);
        String insertRevocation = """
                INSERT INTO saml_certificate_revocation (organization_id, connection_id, fingerprint, revoked_by, revoked_at)
                VALUES ('company', ?, ?, 'owner', '2025-01-02T00:00:00Z')
                """;
        jdbc.update(insertRevocation, "saml", idp.fingerprint());
        jdbc.update(insertRevocation, "saml", sp.fingerprint());
        jdbc.update(insertRevocation, "legacy-unknown", unknown);
        var coordinates = """
                SELECT connection_id, fingerprint, revoked_by, revoked_at FROM saml_certificate_revocation ORDER BY connection_id, fingerprint
                """;
        var before = jdbc.queryForList(coordinates);
        migrations.target("152").load().migrate();
        assertThat(jdbc.queryForList(coordinates)).isEqualTo(before);
        var revocations = new SamlCertificateRevocationRepository(jdbc);
        assertThat(revocations.revokedPublicKeys("company", "saml", true))
                .containsExactlyInAnyOrder(sp.publicKeyFingerprint(), idp.publicKeyFingerprint());
        assertThat(revocations.revokedPublicKeys("company", "legacy-unknown", false)).isEmpty();
        assertThatThrownBy(() -> revocations.revokedPublicKeys("company", "legacy-unknown", true))
                .isInstanceOf(DomainBadRequestException.class).hasMessage("error.loginConnection.saml.unresolvedRevocation");
        assertThat(jdbc.queryForObject("""
                SELECT active_revision_id = 'saml-rev' AND last_tested_revision_id IS NULL
                       AND saml_revoked_at > '2025-01-02T00:00:00Z' FROM login_connection WHERE id = 'saml'
                """, Boolean.class)).isTrue();
        assertThat(jdbc.queryForList("""
                SELECT id FROM login_connection WHERE saml_revoked_at IS NULL AND active_revision_id = last_tested_revision_id
                """, String.class)).containsExactlyInAnyOrder("oidc-standard", "ldap", "cas");
    }

    private void connection(JdbcTemplate jdbc, String key) {
        jdbc.update("""
                INSERT INTO login_connection(id, public_handle, scope_type, organization_id, display_name, adapter_key)
                VALUES (?, ?, 'ORGANIZATION', 'company', ?, ?)
                """, key, "company-" + key, key, key);
    }
}
