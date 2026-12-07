package com.iflytek.skillhub.service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** Reads the exact identity proof saved by the caller's auth transaction. */
@Component
public class NamespaceEnrollmentEligibility {
    private static final String ELIGIBLE_ACCOUNT = """
            u.status = 'ACTIVE' AND NOT u.system_account AND u.merged_to_user_id IS NULL
            """;
    private static final String BINDING_PROOF = """
            SELECT b.*
            FROM namespace_enrollment_verified_binding b
            WHERE b.user_id = :userId AND b.public_binding_id = :bindingId AND b.source_key = :sourceKey
            """;
    private static final String ENTERPRISE_BINDING_PROOF = """
            SELECT b.*
            FROM namespace_enrollment_verified_binding b
            JOIN user_account u ON u.id = b.user_id
            WHERE b.user_id = :userId AND b.organization_id = :organizationId
                AND b.membership_id = :membershipId AND b.external_identity_id = :bindingId AND
            """ + ELIGIBLE_ACCOUNT;

    private final NamedParameterJdbcTemplate jdbc;

    public NamespaceEnrollmentEligibility(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Proof> publicRegistration(String userId, String providerCode, Long bindingId) {
        return proof(BINDING_PROOF, new MapSqlParameterSource("userId", userId).addValue("bindingId", bindingId)
                .addValue("sourceKey", "public:" + providerCode));
    }

    Optional<Proof> enterpriseBinding(String userId, String organizationId, String membershipId, String bindingId) {
        return proof(ENTERPRISE_BINDING_PROOF,
                new MapSqlParameterSource("userId", userId).addValue("organizationId", organizationId)
                        .addValue("membershipId", membershipId).addValue("bindingId", bindingId));
    }

    private Optional<Proof> proof(String sql, MapSqlParameterSource parameters) {
        return jdbc.query(sql, parameters, (rs, row) -> mapProof(rs)).stream().findFirst();
    }

    static Proof mapProof(ResultSet rs) throws SQLException {
        return new Proof(rs.getString("membership_id"), rs.getString("external_identity_id"),
                nullableLong(rs, "public_binding_id"), rs.getString("source_key"),
                nullableLong(rs, "membership_lifecycle"), nullableLong(rs, "external_identity_lifecycle"),
                nullableLong(rs, "public_binding_lifecycle"));
    }

    static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    public record Proof(String organizationMemberId, String externalIdentityId, Long publicBindingId, String sourceKey,
                        Long membershipLifecycle, Long externalIdentityLifecycle, Long publicBindingLifecycle) {}
}
