package com.iflytek.skillhub.auth.merge;

import com.iflytek.skillhub.auth.exception.AuthFlowException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Cross-source checks cannot use the active-only membership or access projections. The account
 * locks held by the caller serialize these queries with incoming links (including direct SQL).
 */
@Repository
public class MergeIdentityRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public MergeIdentityRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Set<String> enterpriseAccounts(Collection<String> users) {
        return Set.copyOf(jdbc.queryForList("""
                SELECT user_id FROM organization_membership WHERE user_id IN (:users)
                UNION SELECT user_id FROM external_identity WHERE user_id IN (:users) AND organization_id IS NOT NULL
                UNION SELECT user_id FROM organization_role_binding WHERE user_id IN (:users)
                UNION SELECT user_id FROM organization_namespace_entitlement_grant WHERE user_id IN (:users)
                UNION SELECT user_id FROM namespace_enrollment_grant WHERE user_id IN (:users) AND organization_id IS NOT NULL
                """, Map.of("users", users), String.class));
    }

    // V65 coordinates, not email, login name or even a shared subject across providers, identify
    // a public shadow. Check both directions: V2-only rows and coordinates owned by a third user
    // must never be silently adopted. Legacy-only bindings remain valid after the backfill.
    void movePublicShadows(String primary, String secondary) {
        var params = Map.of("users", List.of(primary, secondary));
        var shadows = jdbc.query("""
                WITH bindings AS MATERIALIZED (
                    SELECT id, provider_code, subject, user_id,
                           'legacy-oauth-' || md5('skillhub:legacy-oauth:' || provider_code) AS connection_id
                      FROM identity_binding WHERE user_id IN (:users) ORDER BY id FOR UPDATE
                ), candidates AS (
                    SELECT id FROM external_identity WHERE user_id IN (:users) AND organization_id IS NULL
                    UNION
                    SELECT e.id FROM bindings b JOIN external_identity e
                      ON e.connection_id = b.connection_id AND e.issuer = 'urn:skillhub:legacy-oauth'
                     AND e.subject_type = 'legacy-oauth-subject' AND e.subject_value = b.subject
                    UNION
                    SELECT e.id FROM bindings b JOIN external_identity e ON e.id = 'legacy-binding-' || b.id
                )
                SELECT e.id, e.user_id, e.status, c.adapter_key, c.system_key, b.provider_code,
                       b.user_id AS legacy_owner, b.id AS binding_id
                  FROM external_identity e
                  JOIN candidates x ON x.id = e.id
                  JOIN login_connection c ON c.id = e.connection_id AND c.scope_type = 'PLATFORM'
                  LEFT JOIN bindings b ON e.connection_id = b.connection_id
                    AND e.issuer = 'urn:skillhub:legacy-oauth' AND e.subject_type = 'legacy-oauth-subject'
                    AND e.subject_value = b.subject
                 WHERE e.organization_id IS NULL
                 ORDER BY e.id FOR UPDATE OF e FOR SHARE OF c
                """, params, (rs, row) -> {
            String id = rs.getString("id");
            String owner = rs.getString("user_id");
            if (!owner.equals(rs.getString("legacy_owner")) || !"ACTIVE".equals(rs.getString("status"))
                    || !"legacy-oauth".equals(rs.getString("adapter_key"))
                    || !("legacy.oauth." + rs.getString("provider_code")).equals(rs.getString("system_key"))
                    || (id.startsWith("legacy-binding-") && !id.equals("legacy-binding-" + rs.getLong("binding_id")))) {
                throw new AuthFlowException(HttpStatus.CONFLICT, "error.auth.merge.bindingConflict");
            }
            return owner.equals(secondary) ? id : null;
        });
        shadows.removeIf(java.util.Objects::isNull);
        if (!shadows.isEmpty()) {
            int moved = jdbc.update("""
                    UPDATE external_identity SET user_id = :primary, version = version + 1, updated_at = CURRENT_TIMESTAMP
                     WHERE id IN (:ids) AND user_id = :secondary AND organization_id IS NULL
                    """, Map.of("ids", shadows, "primary", primary, "secondary", secondary));
            if (moved != shadows.size()) {
                throw new AuthFlowException(HttpStatus.CONFLICT, "error.auth.merge.bindingConflict");
            }
        }
    }
}
