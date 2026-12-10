package db.migration;

import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.util.HexFormat;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Preserve V151 audit coordinates while pinning each revoked certificate's DER SubjectPublicKeyInfo. */
public class V152__Saml_revoked_signing_keys extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        var connection = context.getConnection();
        try (var sql = connection.createStatement()) {
            sql.execute("""
                    CREATE VIEW saml_revision_signing_certificate AS
                    SELECT c.organization_id, r.connection_id, cert.der,
                           CASE WHEN length(cert.der) BETWEEN 4 AND 262144 AND length(cert.der) % 4 = 0
                                     AND cert.der ~ '^[A-Za-z0-9+/]+={0,2}$'
                                THEN upper(encode(sha256(decode(cert.der, 'base64')), 'hex')) END AS fingerprint
                    FROM login_connection_revision r
                    JOIN login_connection c ON c.id = r.connection_id
                    CROSS JOIN LATERAL jsonb_array_elements_text(
                        jsonb_build_array(r.saml_config->>'spCertificate') || CASE
                            WHEN jsonb_typeof(r.saml_config->'idpCertificates') = 'array' THEN r.saml_config->'idpCertificates'
                            ELSE '[]'::jsonb END
                    ) AS cert(der)
                    WHERE r.saml_config IS NOT NULL AND cert.der IS NOT NULL
                    """);
            sql.execute("ALTER TABLE saml_certificate_revocation ADD COLUMN public_key_sha256 VARCHAR(64)");
            var factory = CertificateFactory.getInstance("X.509");
            var digest = MessageDigest.getInstance("SHA-256");
            sql.setFetchSize(64);
            try (var update = connection.prepareStatement("""
                        UPDATE saml_certificate_revocation SET public_key_sha256 = ? WHERE connection_id = ? AND fingerprint = ?
                        """);
                 var rows = sql.executeQuery("""
                        SELECT t.connection_id, t.fingerprint, decode(c.der, 'base64')
                        FROM saml_certificate_revocation t
                        JOIN LATERAL (SELECT v.der FROM saml_revision_signing_certificate v
                            WHERE v.organization_id = t.organization_id AND v.connection_id = t.connection_id
                              AND v.fingerprint = t.fingerprint LIMIT 1) c ON true
                        """)) {
                while (rows.next()) {
                    try {
                        var cert = factory.generateCertificate(new ByteArrayInputStream(rows.getBytes(3)));
                        update.setString(1, HexFormat.of().withUpperCase().formatHex(digest.digest(cert.getPublicKey().getEncoded())));
                    } catch (CertificateException invalidHistoricalCertificate) {
                        // As with an absent fingerprint, NULL keeps this connection quarantined.
                        continue;
                    }
                    update.setString(2, rows.getString(1));
                    update.setString(3, rows.getString(2));
                    update.executeUpdate();
                }
            }
            sql.execute("""
                    ALTER TABLE saml_certificate_revocation
                        ADD CONSTRAINT ck_saml_revoked_signing_key CHECK (public_key_sha256 ~ '^[0-9A-F]{64}$')
                    """);
            // Retire trial proofs, in-flight authentications and sessions created under the older certificate-only rule.
            sql.execute("""
                    UPDATE login_connection c
                    SET saml_revoked_at = greatest(now(), c.saml_revoked_at + interval '1 microsecond'),
                        last_tested_revision_id = NULL, updated_at = now(), version = version + 1
                    WHERE EXISTS (SELECT 1 FROM saml_certificate_revocation t WHERE t.connection_id = c.id)
                    """);
        }
    }
}
