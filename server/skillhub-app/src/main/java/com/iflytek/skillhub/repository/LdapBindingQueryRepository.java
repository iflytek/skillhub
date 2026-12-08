package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.dto.LdapBindingResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Organization connection management projection that omits directory identifiers. */
@Repository
public class LdapBindingQueryRepository {
    private final JdbcTemplate jdbc;

    public LdapBindingQueryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Page<LdapBindingResponse> list(String organizationId, String connectionId, Pageable page) {
        long total = jdbc.queryForObject("""
                SELECT count(*) FROM external_identity
                WHERE organization_id = ? AND connection_id = ?
                """, Long.class, organizationId, connectionId);
        var rows = jdbc.query("""
                SELECT identity.id, identity.user_id, account.display_name, identity.status
                FROM external_identity identity
                JOIN user_account account ON account.id = identity.user_id
                WHERE identity.organization_id = ? AND identity.connection_id = ?
                ORDER BY identity.created_at DESC, identity.id
                LIMIT ? OFFSET ?
                """, (rs, row) -> new LdapBindingResponse(rs.getString("id"), rs.getString("user_id"),
                        rs.getString("display_name"), rs.getString("status")),
                organizationId, connectionId, page.getPageSize(), page.getOffset());
        return new PageImpl<>(rows, page, total);
    }
}
