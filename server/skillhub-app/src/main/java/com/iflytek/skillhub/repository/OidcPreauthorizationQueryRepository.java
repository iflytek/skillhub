package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.dto.OidcPreauthorizationCandidateResponse;
import com.iflytek.skillhub.dto.PageResponse;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class OidcPreauthorizationQueryRepository {
    // SCIM stores the immutable source coordinate as connection ID + ':' + externalId.
    // Feishu also provisions DIRECTORY members, so source_type alone is insufficient.
    private static final String SCIM_MEMBERS = """
            FROM organization_membership m
            JOIN directory_connection d ON d.organization_id = m.organization_id
                AND d.id = split_part(m.source_id, ':', 1) AND d.protocol = 'SCIM_2_0'
            """;
    private static final String SCOPE = """
            WHERE m.organization_id = ? AND m.source_type = 'DIRECTORY' AND strpos(m.source_id, ':') > 0
            """;
    private static final String ELIGIBLE = SCOPE + " AND m.status = 'PROVISIONED' AND m.user_id IS NULL ";
    private static final String CANDIDATES = """
            SELECT m.id, m.display_name, m.source_user_name, c.id AS claim_id, c.login_connection_id
            """ + SCIM_MEMBERS + """
            LEFT JOIN LATERAL (
                SELECT s.id, s.login_connection_id FROM preprovisioned_login_subject s
                WHERE s.organization_id = m.organization_id AND s.membership_id = m.id
                    AND s.status = 'ACTIVE' AND s.subject_type = 'oidc'
                ORDER BY s.created_at, s.id LIMIT 1
            ) c ON TRUE
            """ + ELIGIBLE;
    private static final RowMapper<OidcPreauthorizationCandidateResponse> CANDIDATE = (row, index) ->
            new OidcPreauthorizationCandidateResponse(row.getString("id"), row.getString("display_name"),
                    row.getString("source_user_name"), row.getString("claim_id"), row.getString("login_connection_id"));

    private final JdbcTemplate jdbc;

    public OidcPreauthorizationQueryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public PageResponse<OidcPreauthorizationCandidateResponse> candidates(String organizationId, int page, int size) {
        var rows = jdbc.query(CANDIDATES + " ORDER BY m.source_user_name, m.id LIMIT ? OFFSET ?",
                CANDIDATE, organizationId, size, (long) page * size);
        long total = jdbc.queryForObject("SELECT COUNT(*) " + SCIM_MEMBERS + ELIGIBLE, Long.class, organizationId);
        return new PageResponse<>(rows, total, page, size);
    }

    public Optional<OidcPreauthorizationCandidateResponse> lockCandidate(String organizationId, String membershipId) {
        return jdbc.query(CANDIDATES + " AND m.id = ? FOR UPDATE OF m", CANDIDATE, organizationId, membershipId)
                .stream().findFirst();
    }

    public boolean isScimMember(String organizationId, String membershipId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 " + SCIM_MEMBERS + SCOPE
                + " AND m.id = ?)", Boolean.class, organizationId, membershipId));
    }
}
