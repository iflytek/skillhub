package com.iflytek.skillhub.repository;

import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Read-only projections used by the organization login policy preview. */
@Repository
public class OrganizationLoginPolicyQueryRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public OrganizationLoginPolicyQueryRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long activeMemberCount(String organizationId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM organization_membership
                WHERE organization_id = :organizationId AND status = 'ACTIVE'
                """, Map.of("organizationId", organizationId), Long.class);
    }

    public long unboundMemberCount(String organizationId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM organization_membership m
                WHERE m.organization_id = :organizationId AND m.status = 'ACTIVE'
                  AND NOT EXISTS (
                    SELECT 1 FROM external_identity i
                    WHERE i.organization_id = m.organization_id
                      AND i.user_id = m.user_id
                      AND i.status = 'ACTIVE'
                  )
                """, Map.of("organizationId", organizationId), Long.class);
    }
}
