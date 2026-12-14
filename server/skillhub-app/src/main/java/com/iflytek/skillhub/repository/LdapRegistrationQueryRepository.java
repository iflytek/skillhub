package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryType;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.dto.CasRegistrationListItem;
import com.iflytek.skillhub.dto.LdapRegistrationCandidateResponse;
import com.iflytek.skillhub.dto.LdapRegistrationListItem;
import com.iflytek.skillhub.dto.LdapRegistrationResponse.Status;
import com.iflytek.skillhub.dto.PageResponse;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class LdapRegistrationQueryRepository {
    private static final String REGISTRATIONS = """
            FROM preprovisioned_login_subject r
            JOIN organization_membership m ON m.organization_id = r.organization_id AND m.id = r.membership_id
            WHERE r.organization_id = :organization AND r.login_connection_id = :connection AND r.first_login_only
              AND r.subject_type IN (:subjectTypes)
            """;
    private static final String CANDIDATES = """
            FROM organization_membership m
            WHERE m.organization_id = ? AND m.status = 'PROVISIONED' AND m.user_id IS NULL
              AND NOT EXISTS (
                  SELECT 1 FROM preprovisioned_login_subject r
                  WHERE r.organization_id = m.organization_id AND r.membership_id = m.id AND r.status = 'ACTIVE'
              )
            """;

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;

    public LdapRegistrationQueryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
    }

    public PageResponse<LdapRegistrationListItem> list(String organizationId, String connectionId, int page, int size) {
        return list(organizationId, connectionId, page, size, LdapDirectoryType.SUBJECT_TYPES,
                (row, index) -> new LdapRegistrationListItem(row.getString("id"), row.getString("membership_id"),
                        row.getString("display_name"), Status.valueOf(row.getString("registration_status"))));
    }

    public PageResponse<CasRegistrationListItem> listBySubjectType(String organizationId, String connectionId,
                                                                   String subjectType, int page, int size) {
        return list(organizationId, connectionId, page, size, Set.of(subjectType),
                (row, index) -> new CasRegistrationListItem(row.getString("id"), row.getString("membership_id"),
                        row.getString("display_name"), row.getString("subject_value"),
                        Status.valueOf(row.getString("registration_status"))));
    }

    public PageResponse<CasRegistrationListItem> listCas(String organizationId, String connectionId, int page, int size) {
        return listBySubjectType(organizationId, connectionId, SubjectType.CAS.value(), page, size);
    }

    public PageResponse<CasRegistrationListItem> listSaml(String organizationId, String connectionId, int page, int size) {
        return listBySubjectType(organizationId, connectionId, SubjectType.SAML.value(), page, size);
    }

    private <T> PageResponse<T> list(String organizationId, String connectionId, int page, int size,
                                     Set<String> subjectTypes, RowMapper<T> mapper) {
        var parameters = Map.of("organization", organizationId, "connection", connectionId,
                "subjectTypes", subjectTypes, "size", size, "offset", (long) page * size);
        var items = namedJdbc.query("""
                SELECT r.id, r.membership_id, m.display_name, r.subject_value,
                       CASE WHEN r.status = 'ACTIVE' THEN 'PENDING' ELSE r.status END AS registration_status
                """ + REGISTRATIONS + " ORDER BY r.created_at DESC, r.id LIMIT :size OFFSET :offset", parameters, mapper);
        long total = namedJdbc.queryForObject("SELECT COUNT(*) " + REGISTRATIONS, parameters, Long.class);
        return new PageResponse<>(items, total, page, size);
    }

    public PageResponse<LdapRegistrationCandidateResponse> candidates(String organizationId, int page, int size) {
        var items = jdbc.query("SELECT m.id, m.display_name " + CANDIDATES
                        + " ORDER BY m.display_name NULLS LAST, m.id LIMIT ? OFFSET ?",
                (row, index) -> new LdapRegistrationCandidateResponse(row.getString("id"), row.getString("display_name")),
                organizationId, size, (long) page * size);
        long total = jdbc.queryForObject("SELECT COUNT(*) " + CANDIDATES, Long.class, organizationId);
        return new PageResponse<>(items, total, page, size);
    }

    public boolean lockPendingMembership(String organizationId, String membershipId, long version) {
        return !jdbc.queryForList("""
                SELECT id FROM organization_membership
                WHERE organization_id = ? AND id = ? AND version = ? AND status = 'PROVISIONED' AND user_id IS NULL
                FOR UPDATE
                """, String.class, organizationId, membershipId, version).isEmpty();
    }
}
