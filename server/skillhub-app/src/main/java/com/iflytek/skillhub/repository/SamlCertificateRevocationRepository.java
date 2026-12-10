package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Connection-local, permanent certificate revocations, independent of the currently selected revision. */
@Repository
public class SamlCertificateRevocationRepository {
    private final JdbcTemplate jdbc;

    public SamlCertificateRevocationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Set<String> revokedPublicKeys(String org, String id, boolean requireResolved) {
        return jdbc.query("""
                SELECT public_key_sha256 FROM saml_certificate_revocation WHERE organization_id = ? AND connection_id = ?
                """, rs -> {
                    var keys = new HashSet<String>();
                    while (rs.next()) {
                        String key = rs.getString(1);
                        if (key != null) {
                            keys.add(key);
                        } else if (requireResolved) {
                            throw new DomainBadRequestException("error.loginConnection.saml.unresolvedRevocation");
                        }
                    }
                    return keys;
                }, org, id);
    }

    public Optional<String> findRetainedCertificate(String org, String id, String fingerprint) {
        return jdbc.query("""
                SELECT der FROM saml_revision_signing_certificate
                WHERE organization_id = ? AND connection_id = ? AND fingerprint = ? LIMIT 1
                """, (rs, row) -> rs.getString("der"), org, id, fingerprint).stream().findFirst();
    }

    /** Caller holds the connection write lock, so variants of an already revoked key are idempotent. */
    public boolean revoke(String org, String id, String fingerprint, String publicKeySha256, String actor, Instant now) {
        return jdbc.update("""
                INSERT INTO saml_certificate_revocation (organization_id, connection_id, fingerprint, public_key_sha256, revoked_by, revoked_at)
                SELECT ?, ?, ?, ?, ?, ? WHERE NOT EXISTS (
                    SELECT 1 FROM saml_certificate_revocation WHERE organization_id = ? AND connection_id = ? AND public_key_sha256 = ?)
                """, org, id, fingerprint, publicKeySha256, actor, Timestamp.from(now), org, id, publicKeySha256) == 1;
    }
}
