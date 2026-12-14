package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.dto.LdapBindingResponse;
import java.util.Map;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Organization connection management projection that omits directory identifiers. */
@Repository
public class LdapBindingQueryRepository {
    private static final String BINDINGS = """
            FROM external_identity identity
            JOIN user_account account ON account.id = identity.user_id
            WHERE identity.organization_id = :organization AND identity.connection_id = :connection
              AND identity.subject_type IN (:subjectTypes)
            """;
    private final NamedParameterJdbcTemplate jdbc;

    public LdapBindingQueryRepository(JdbcTemplate jdbc) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
    }

    public Page<LdapBindingResponse> list(String organizationId, String connectionId, Set<String> subjectTypes,
                                          Pageable page) {
        var parameters = Map.of("organization", organizationId, "connection", connectionId, "subjectTypes", subjectTypes,
                "size", page.getPageSize(), "offset", page.getOffset());
        long total = jdbc.queryForObject("SELECT COUNT(*) " + BINDINGS, parameters, Long.class);
        var rows = jdbc.query("""
                SELECT identity.id, identity.user_id, account.display_name, identity.status
                """ + BINDINGS + " ORDER BY identity.created_at DESC, identity.id LIMIT :size OFFSET :offset",
                parameters, (rs, row) -> new LdapBindingResponse(rs.getString("id"), rs.getString("user_id"),
                        rs.getString("display_name"), rs.getString("status")));
        return new PageImpl<>(rows, page, total);
    }
}
