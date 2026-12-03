package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.namespace.NamespaceEffectiveMember;
import com.iflytek.skillhub.domain.namespace.NamespaceEffectiveMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import java.util.List;
import java.util.Locale;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * PostgreSQL query for handover recipients across manual membership and active source grants.
 */
@Repository
public class JdbcNamespaceEffectiveMemberRepository implements NamespaceEffectiveMemberRepository {

    private static final String EFFECTIVE_MEMBERS = """
            WITH candidates AS (
                SELECT member.user_id, member.role AS namespace_role
                  FROM namespace_member member
                 WHERE member.namespace_id = :namespaceId
                UNION ALL
                SELECT grant_row.user_id, grant_row.namespace_role
                  FROM organization_namespace_entitlement_grant grant_row
                  JOIN organization_membership membership
                    ON membership.organization_id = grant_row.organization_id
                   AND membership.user_id = grant_row.user_id
                   AND membership.status = 'ACTIVE'
                  JOIN organization organization
                    ON organization.id = grant_row.organization_id
                   AND organization.status = 'ACTIVE'
                 WHERE grant_row.namespace_id = :namespaceId
                   AND grant_row.status = 'ACTIVE'
            ),
            effective AS (
                SELECT user_id,
                       CASE MIN(CASE namespace_role
                           WHEN 'OWNER' THEN 0
                           WHEN 'ADMIN' THEN 1
                           ELSE 2
                       END)
                           WHEN 0 THEN 'OWNER'
                           WHEN 1 THEN 'ADMIN'
                           ELSE 'MEMBER'
                       END AS namespace_role
                  FROM candidates
                 GROUP BY user_id
            )
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcNamespaceEffectiveMemberRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Page<NamespaceEffectiveMember> searchEligibleMembers(
            Long namespaceId,
            String excludedUserId,
            String keyword,
            Pageable pageable
    ) {
        String normalizedKeyword = keyword == null || keyword.isBlank()
                ? null
                : "%" + keyword.trim().toLowerCase(Locale.ROOT) + "%";
        MapSqlParameterSource parameters = new MapSqlParameterSource()
                .addValue("namespaceId", namespaceId)
                .addValue("excludedUserId", excludedUserId)
                .addValue("keyword", normalizedKeyword)
                .addValue("limit", pageable.getPageSize())
                .addValue("offset", pageable.getOffset());
        String filters = """
                  JOIN user_account account
                    ON account.id = effective.user_id
                   AND account.status = 'ACTIVE'
                   AND account.system_account = FALSE
                 WHERE effective.user_id <> :excludedUserId
                   AND (CAST(:keyword AS TEXT) IS NULL
                        OR LOWER(account.display_name) LIKE CAST(:keyword AS TEXT))
                """;
        Long total = jdbc.queryForObject(
                EFFECTIVE_MEMBERS + "SELECT COUNT(*) FROM effective " + filters,
                parameters,
                Long.class);
        List<NamespaceEffectiveMember> members = jdbc.query(
                EFFECTIVE_MEMBERS + """
                        SELECT effective.user_id, effective.namespace_role
                          FROM effective
                        """ + filters + """
                         ORDER BY LOWER(account.display_name), effective.user_id
                         LIMIT :limit OFFSET :offset
                        """,
                parameters,
                (row, index) -> new NamespaceEffectiveMember(
                        row.getString("user_id"),
                        NamespaceRole.valueOf(row.getString("namespace_role"))));
        return new PageImpl<>(members, pageable, total == null ? 0 : total);
    }
}
