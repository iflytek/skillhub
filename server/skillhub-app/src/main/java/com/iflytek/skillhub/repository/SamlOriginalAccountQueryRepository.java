package com.iflytek.skillhub.repository;

import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Reads the account, membership and exact external binding that authorized the original session. */
@Repository
public class SamlOriginalAccountQueryRepository {
    private final JdbcTemplate jdbc;

    public SamlOriginalAccountQueryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<String> targetAdapter(String organizationId, String targetId) {
        return jdbc.query("SELECT adapter_key FROM login_connection WHERE organization_id = ? AND id = ?",
                (rs, index) -> rs.getString(1), organizationId, targetId).stream().findFirst();
    }

    public Optional<Member> activeMember(String organizationId, String userId) {
        return jdbc.query("""
                SELECT m.id, m.authority_version, o.authority_version
                FROM organization o
                JOIN organization_membership m ON m.organization_id = o.id
                JOIN user_account u ON u.id = m.user_id
                WHERE o.id = ? AND u.id = ? AND o.status = 'ACTIVE' AND m.status = 'ACTIVE'
                  AND u.status = 'ACTIVE' AND NOT u.system_account AND u.merged_to_user_id IS NULL
                """, (rs, row) -> new Member(rs.getString(1), rs.getLong(2), rs.getLong(3)),
                organizationId, userId).stream().findFirst();
    }

    public Optional<OidcIdentity> currentOidc(String sessionHash, String organizationId, String userId,
                                             Member member) {
        // The final association transaction holds these locks through its identity write. A fresh
        // SQL projection also sees changes made after an earlier check in the same request.
        String lock = TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly() ? " FOR SHARE OF c, i, s" : "";
        return jdbc.query("""
                SELECT c.id, c.active_revision_id, c.version, i.id, c.public_handle, i.issuer, i.subject_value
                FROM identity_session_origin s
                JOIN login_connection c ON c.id = s.login_connection_id AND c.organization_id = s.organization_id
                JOIN external_identity i ON i.id = s.external_identity_id AND i.connection_id = c.id
                    AND i.organization_id = s.organization_id AND i.user_id = s.user_id
                WHERE s.session_key_hash = ? AND s.organization_id = ? AND s.user_id = ?
                  AND s.membership_id = ? AND s.membership_authority_version = ? AND s.organization_authority_version = ?
                  AND s.assurance = 'oidc.id_token' AND s.revoked_at IS NULL
                  AND c.adapter_key = 'oidc-standard' AND c.status = 'ACTIVE' AND c.active_revision_id IS NOT NULL
                  AND i.subject_type = 'oidc' AND i.status = 'ACTIVE'
                """ + lock, (rs, row) -> new OidcIdentity(new Source(rs.getString(1), rs.getString(2), rs.getLong(3),
                        rs.getString(4)), rs.getString(5), rs.getString(6), rs.getString(7)),
                sessionHash, organizationId, userId, member.id(), member.version(), member.organizationVersion())
                .stream().findFirst();
    }

    public record Member(String id, long version, long organizationVersion) {}

    public record Source(String connectionId, String revisionId, long connectionVersion, String identityId) {}

    public record OidcIdentity(Source source, String publicHandle, String issuer, String subject) {
        @Override public String toString() { return "OidcIdentity[REDACTED]"; }
    }
}
