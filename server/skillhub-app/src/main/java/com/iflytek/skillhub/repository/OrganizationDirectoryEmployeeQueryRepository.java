package com.iflytek.skillhub.repository;

import static com.iflytek.skillhub.repository.OidcPreauthorizationQueryRepository.ACTIVE_OIDC_CLAIM;
import static com.iflytek.skillhub.repository.OidcPreauthorizationQueryRepository.ELIGIBLE;

import com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.dto.OrganizationDirectoryEmployeeResponse;
import com.iflytek.skillhub.dto.OrganizationDirectoryEmployeeSummary;
import com.iflytek.skillhub.dto.OrganizationDirectoryEmployeeSummary.PendingRegistration;
import com.iflytek.skillhub.dto.PageResponse;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Joins the source, identity and claim records for one scoped employee or a page of employees. */
@Repository
public class OrganizationDirectoryEmployeeQueryRepository {
    // Both SCIM and Feishu persist a source coordinate of connection ID + ':' + external ID.
    static final String DIRECTORY_SOURCE = """
            m.source_type = 'DIRECTORY' AND d.organization_id = m.organization_id
            AND d.id = SUBSTRING(m.source_id FROM 1 FOR NULLIF(POSITION(':' IN m.source_id), 0) - 1)
            """;
    private static final String SCOPE = """
            FROM organization_membership m JOIN directory_connection d ON
            """ + DIRECTORY_SOURCE + " WHERE m.organization_id = :organizationId";
    private static final String MEMBERS = """
            SELECT m.id, m.organization_id, m.user_id, m.display_name, m.status,
                   d.id AS directory_connection_id, d.protocol
            """ + SCOPE;
    private static final String SEARCH = """
             AND (:q = '' OR strpos(lower(m.display_name), lower(:q)) > 0 OR strpos(lower(m.id), lower(:q)) > 0)
            """;
    private static final String ORDER = " ORDER BY lower(m.display_name) NULLS LAST, m.id";
    private static final String BY_ID = MEMBERS + " AND m.id = :membershipId";
    private static final String LIST = project(MEMBERS + SEARCH + ORDER + " LIMIT :size OFFSET :offset") + ORDER;
    private static final String DETAIL = project(BY_ID);

    private final NamedParameterJdbcTemplate jdbc;

    public OrganizationDirectoryEmployeeQueryRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public PageResponse<OrganizationDirectoryEmployeeSummary> list(String organizationId, String query, int page, int size,
                                                                    RegistrationVisibility visibility) {
        var params = registrationParams(organizationId, visibility).addValue("q", query);
        long total = jdbc.queryForObject("SELECT COUNT(*) " + SCOPE + SEARCH, params, Long.class);
        var items = jdbc.query(LIST, params.addValue("size", size).addValue("offset", (long) page * size),
                (row, index) -> new OrganizationDirectoryEmployeeSummary(row.getString("id"),
                        row.getString("display_name"), source(row), membershipStatus(row), row.getBoolean("oidc_linked"),
                        pendingRegistration(row), row.getBoolean("registration_allowed")));
        return new PageResponse<>(items, total, page, size);
    }

    public Optional<OrganizationDirectoryEmployeeResponse> find(String organizationId, String membershipId,
                                                                  RegistrationVisibility visibility,
                                                                  boolean viewDirectoryConnection) {
        return jdbc.query(DETAIL, registrationParams(organizationId, visibility).addValue("membershipId", membershipId),
                        (row, index) -> new OrganizationDirectoryEmployeeResponse(row.getString("id"),
                                row.getString("display_name"), source(row), membershipStatus(row),
                                row.getBoolean("oidc_linked"), pendingRegistration(row),
                                row.getBoolean("registration_allowed"),
                                viewDirectoryConnection ? row.getString("directory_connection_id") : null))
                .stream().findFirst();
    }

    public Optional<Member> findMember(String organizationId, String membershipId) {
        return jdbc.query(BY_ID, Map.of("organizationId", organizationId, "membershipId", membershipId),
                        (row, index) -> new Member(row.getString("id"), row.getString("directory_connection_id"),
                                row.getString("user_id"), source(row), membershipStatus(row)))
                .stream().findFirst();
    }

    private static String project(String members) {
        // Login associates the identity with the account in this organization. Where an exact
        // coordinate has a live or consumed claim, login also requires that claim's membership.
        return """
                SELECT m.id, m.display_name, m.status, m.directory_connection_id, m.protocol,
                       EXISTS (SELECT 1 FROM external_identity i
                               WHERE i.organization_id = m.organization_id AND i.user_id = m.user_id
                                 AND i.subject_type = 'oidc' AND i.status = 'ACTIVE'
                                 AND NOT EXISTS (SELECT 1 FROM preprovisioned_login_subject p
                                                 WHERE p.organization_id = i.organization_id
                                                   AND p.login_connection_id = i.connection_id
                                                   AND p.issuer = i.issuer AND p.subject_type = i.subject_type
                                                   AND p.subject_value = i.subject_value
                                                   AND p.status IN ('ACTIVE', 'CONSUMED') AND p.membership_id <> m.id))
                           AS oidc_linked,
                       CASE WHEN c.first_login_only THEN c.id END AS claim_id,
                       CASE WHEN c.first_login_only THEN c.login_connection_id END AS login_connection_id,
                       (:registrationEnabled AND m.protocol = 'SCIM_2_0' AND c.id IS NULL AND %s)
                           AS registration_allowed
                FROM (%s) m
                LEFT JOIN LATERAL (
                    SELECT s.id, s.login_connection_id, s.first_login_only FROM preprovisioned_login_subject s
                    WHERE :canManageRegistration AND m.protocol = 'SCIM_2_0' AND %s
                    ORDER BY s.first_login_only DESC, s.created_at, s.id LIMIT 1
                ) c ON TRUE
                """.formatted(ELIGIBLE, members, ACTIVE_OIDC_CLAIM);
    }

    private static MapSqlParameterSource registrationParams(String organizationId, RegistrationVisibility visibility) {
        return new MapSqlParameterSource("organizationId", organizationId)
                .addValue("canManageRegistration", visibility != RegistrationVisibility.HIDDEN)
                .addValue("registrationEnabled", visibility == RegistrationVisibility.REGISTRATION_ENABLED);
    }

    private static DirectoryConnectionProtocol source(ResultSet row) throws SQLException {
        return DirectoryConnectionProtocol.valueOf(row.getString("protocol"));
    }

    private static OrganizationMembershipStatus membershipStatus(ResultSet row) throws SQLException {
        return OrganizationMembershipStatus.valueOf(row.getString("status"));
    }

    private static PendingRegistration pendingRegistration(ResultSet row) throws SQLException {
        String claimId = row.getString("claim_id");
        return claimId == null ? null : new PendingRegistration(claimId, row.getString("login_connection_id"));
    }

    public enum RegistrationVisibility {
        HIDDEN, WITHDRAW_ONLY, REGISTRATION_ENABLED
    }

    public record Member(String membershipId, String directoryConnectionId, String userId,
                         DirectoryConnectionProtocol source, OrganizationMembershipStatus membershipStatus) {}
}
