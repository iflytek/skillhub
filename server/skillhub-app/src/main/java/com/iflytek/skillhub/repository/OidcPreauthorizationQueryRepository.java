package com.iflytek.skillhub.repository;

import static com.iflytek.skillhub.repository.OrganizationDirectoryEmployeeQueryRepository.DIRECTORY_SOURCE;

import com.iflytek.skillhub.dto.OidcPreauthorizationCandidateResponse;
import com.iflytek.skillhub.dto.PageResponse;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class OidcPreauthorizationQueryRepository {
    private static final String SCIM_MEMBERS = """
            FROM organization_membership m
            JOIN directory_connection d ON
            """ + DIRECTORY_SOURCE + " AND d.protocol = 'SCIM_2_0' ";
    private static final String SCOPE = " WHERE m.organization_id = ? ";
    static final String ELIGIBLE = "m.status = 'PROVISIONED' AND m.user_id IS NULL";
    static final String ACTIVE_OIDC_CLAIM = """
            s.organization_id = m.organization_id AND s.membership_id = m.id
            AND s.status = 'ACTIVE' AND s.subject_type = 'oidc'
            """;
    private static final String PROJECTION = """
            SELECT m.id, m.display_name, m.source_user_name, c.id AS claim_id, c.login_connection_id,
                   lc.display_name AS login_connection_name
            """;
    // Legacy OIDC claims block registration. Only first-login grants are visible for withdrawal.
    private static final String MEMBERS_WITH_CLAIMS = SCIM_MEMBERS + """
            LEFT JOIN LATERAL (
                SELECT s.id, s.login_connection_id, s.first_login_only FROM preprovisioned_login_subject s
                WHERE %s
                ORDER BY s.first_login_only DESC, s.created_at, s.id LIMIT 1
            ) c ON TRUE
            LEFT JOIN login_connection lc ON lc.id = c.login_connection_id AND lc.organization_id = m.organization_id
            """.formatted(ACTIVE_OIDC_CLAIM) + SCOPE;
    private static final String VISIBLE = MEMBERS_WITH_CLAIMS
            + " AND (c.first_login_only OR (? AND c.id IS NULL AND " + ELIGIBLE + "))";
    private static final RowMapper<OidcPreauthorizationCandidateResponse> CANDIDATE = (row, index) ->
            new OidcPreauthorizationCandidateResponse(row.getString("id"), row.getString("display_name"),
                    row.getString("source_user_name"), row.getString("claim_id"), row.getString("login_connection_id"),
                    row.getString("login_connection_name"));

    private final JdbcTemplate jdbc;

    public OidcPreauthorizationQueryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public PageResponse<OidcPreauthorizationCandidateResponse> candidates(String organizationId,
            boolean registrationEnabled, int page, int size) {
        var rows = jdbc.query(PROJECTION + VISIBLE + " ORDER BY m.source_user_name, m.id LIMIT ? OFFSET ?",
                CANDIDATE, organizationId, registrationEnabled, size, (long) page * size);
        long total = jdbc.queryForObject("SELECT COUNT(*) " + VISIBLE, Long.class, organizationId, registrationEnabled);
        return new PageResponse<>(rows, total, page, size);
    }

    public Counts count(String organizationId, boolean registrationEnabled) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FILTER (WHERE c.first_login_only) AS pending,
                       COUNT(*) FILTER (WHERE c.id IS NULL AND %s) AS eligible
                """.formatted(ELIGIBLE) + VISIBLE,
                (row, index) -> new Counts(row.getLong("eligible"), row.getLong("pending")),
                organizationId, registrationEnabled);
    }

    public record Counts(long eligible, long pending) {}

    public Optional<OidcPreauthorizationCandidateResponse> lockCandidate(String organizationId, String membershipId) {
        return jdbc.query(PROJECTION + MEMBERS_WITH_CLAIMS + " AND " + ELIGIBLE + " AND m.id = ? FOR UPDATE OF m",
                        CANDIDATE, organizationId, membershipId)
                .stream().findFirst();
    }

    public boolean isScimMember(String organizationId, String membershipId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 " + SCIM_MEMBERS + SCOPE
                + " AND m.id = ?)", Boolean.class, organizationId, membershipId));
    }
}
