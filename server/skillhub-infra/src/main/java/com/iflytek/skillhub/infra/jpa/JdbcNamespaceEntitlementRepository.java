package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.namespace.EffectiveNamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessGrantRepository;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementGrantStatus;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementMappingStatus;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementRepository;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

/** Tenant-scoped SQL for entitlement policy, source-owned grants and immutable run snapshots. */
@Repository
public class JdbcNamespaceEntitlementRepository
        implements NamespaceEntitlementRepository, NamespaceAccessGrantRepository {

    private static final RowMapper<Mapping> MAPPING = (row, index) -> new Mapping(
            row.getString("id"),
            row.getString("organization_id"),
            row.getString("directory_connection_id"),
            row.getString("external_group_id"),
            row.getLong("namespace_id"),
            NamespaceRole.valueOf(row.getString("namespace_role")),
            NamespaceEntitlementMappingStatus.valueOf(row.getString("status")),
            row.getLong("revision"),
            row.getString("created_by"),
            row.getString("updated_by"),
            instant(row, "created_at"),
            instant(row, "updated_at"));

    private static final RowMapper<Grant> GRANT = (row, index) -> new Grant(
            row.getString("id"),
            row.getString("organization_id"),
            row.getString("mapping_id"),
            row.getString("directory_connection_id"),
            row.getString("external_group_id"),
            row.getLong("namespace_id"),
            row.getString("user_id"),
            NamespaceRole.valueOf(row.getString("namespace_role")),
            NamespaceEntitlementGrantStatus.valueOf(row.getString("status")),
            row.getLong("revision"),
            instant(row, "created_at"),
            instant(row, "updated_at"));

    private static final RowMapper<Run> RUN = (row, index) -> new Run(
            row.getString("id"),
            row.getString("organization_id"),
            row.getString("mapping_id"),
            row.getString("status"),
            row.getLong("mapping_revision"),
            row.getString("source_revision"),
            row.getLong("namespace_revision"),
            row.getString("changes"),
            row.getString("result"),
            row.getString("error_code"),
            nullableInstant(row, "expires_at"),
            row.getString("created_by"),
            instant(row, "created_at"),
            nullableInstant(row, "applied_at"));

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcNamespaceEntitlementRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Mapping> listMappings(String organizationId) {
        return jdbc.query("""
                SELECT * FROM organization_namespace_entitlement_mapping
                 WHERE organization_id = :organization
                 ORDER BY created_at DESC, id DESC
                """, params().addValue("organization", organizationId), MAPPING);
    }

    @Override
    public Optional<Mapping> findMapping(String organizationId, String mappingId) {
        return jdbc.query("""
                SELECT * FROM organization_namespace_entitlement_mapping
                 WHERE organization_id = :organization AND id = :mapping
                """, params().addValue("organization", organizationId).addValue("mapping", mappingId),
                MAPPING).stream().findFirst();
    }

    @Override
    public Optional<Mapping> findMappingForUpdate(String organizationId, String mappingId) {
        return jdbc.query("""
                SELECT * FROM organization_namespace_entitlement_mapping
                 WHERE organization_id = :organization AND id = :mapping
                 FOR UPDATE
                """, params().addValue("organization", organizationId).addValue("mapping", mappingId),
                MAPPING).stream().findFirst();
    }

    @Override
    public Optional<Mapping> findMappingByGroup(
            String organizationId, String connectionId, String externalGroupId, Long namespaceId) {
        return jdbc.query("""
                SELECT * FROM organization_namespace_entitlement_mapping
                 WHERE organization_id = :organization AND directory_connection_id = :connection
                   AND external_group_id = :externalGroup AND namespace_id = :namespace
                """, params().addValue("organization", organizationId)
                .addValue("connection", connectionId)
                .addValue("externalGroup", externalGroupId)
                .addValue("namespace", namespaceId), MAPPING).stream().findFirst();
    }

    @Override
    public Mapping insertMapping(
            String id, String organizationId, String connectionId, String externalGroupId,
            Long namespaceId, NamespaceRole role, String actor, Instant now) {
        return jdbc.queryForObject("""
                INSERT INTO organization_namespace_entitlement_mapping
                    (id, organization_id, directory_connection_id, external_group_id, namespace_id,
                     namespace_role, status, revision, created_by, updated_by, created_at, updated_at)
                VALUES (:id, :organization, :connection, :externalGroup, :namespace, :role,
                        'ACTIVE', 0, :actor, :actor, :now, :now)
                RETURNING *
                """, params().addValue("id", id)
                .addValue("organization", organizationId)
                .addValue("connection", connectionId)
                .addValue("externalGroup", externalGroupId)
                .addValue("namespace", namespaceId)
                .addValue("role", role.name())
                .addValue("actor", actor)
                .addValue("now", timestamp(now)), MAPPING);
    }

    @Override
    public Mapping updateMappingRole(
            String organizationId, String mappingId, NamespaceRole role,
            String actor, Instant now) {
        discardMappingApprovals(organizationId, mappingId);
        return jdbc.queryForObject("""
                UPDATE organization_namespace_entitlement_mapping
                   SET namespace_role = :role, revision = revision + 1,
                       updated_by = :actor, updated_at = :now
                 WHERE organization_id = :organization AND id = :mapping
                RETURNING *
                """, params().addValue("organization", organizationId)
                .addValue("mapping", mappingId)
                .addValue("role", role.name())
                .addValue("actor", actor)
                .addValue("now", timestamp(now)), MAPPING);
    }

    @Override
    public Mapping reactivateMapping(
            String organizationId, String mappingId, NamespaceRole role,
            String actor, Instant now) {
        return jdbc.queryForObject("""
                UPDATE organization_namespace_entitlement_mapping
                   SET namespace_role = :role, status = 'ACTIVE', revision = revision + 1,
                       updated_by = :actor, updated_at = :now
                 WHERE organization_id = :organization AND id = :mapping AND status = 'ARCHIVED'
                RETURNING *
                """, params().addValue("organization", organizationId)
                .addValue("mapping", mappingId)
                .addValue("role", role.name())
                .addValue("actor", actor)
                .addValue("now", timestamp(now)), MAPPING);
    }

    @Override
    public Mapping changeMappingStatus(
            String organizationId, String mappingId, NamespaceEntitlementMappingStatus status,
            String actor, Instant now) {
        discardMappingApprovals(organizationId, mappingId);
        return jdbc.queryForObject("""
                UPDATE organization_namespace_entitlement_mapping
                   SET status = :status, revision = revision + 1, updated_by = :actor, updated_at = :now
                 WHERE organization_id = :organization AND id = :mapping
                RETURNING *
                """, params().addValue("organization", organizationId)
                .addValue("mapping", mappingId)
                .addValue("status", status.name())
                .addValue("actor", actor)
                .addValue("now", timestamp(now)), MAPPING);
    }

    private void discardMappingApprovals(String organizationId, String mappingId) {
        jdbc.update("""
                DELETE FROM organization_namespace_entitlement_approval
                 WHERE organization_id = :organization AND mapping_id = :mapping
                """, params().addValue("organization", organizationId).addValue("mapping", mappingId));
    }

    @Override
    public List<Approval> findApprovalsByMapping(String mappingId) {
        return jdbc.query("""
                SELECT membership_id, membership_authority_version, connection_authority_version
                FROM organization_namespace_entitlement_approval WHERE mapping_id = :mapping
                """, params().addValue("mapping", mappingId), (row, index) -> new Approval(
                row.getString("membership_id"), row.getLong("membership_authority_version"),
                row.getLong("connection_authority_version")));
    }

    @Override
    public boolean approveMembership(Mapping mapping, String groupId, Approval approval, String runId, String actor) {
        // The mapping, namespace and connection are already locked. Recheck the membership under a
        // shared lock because a SCIM profile/status update can proceed independently of the group.
        return jdbc.update("""
                INSERT INTO organization_namespace_entitlement_approval
                    (mapping_id, membership_id, organization_id, directory_connection_id, external_group_id,
                     group_id, namespace_id, namespace_role, mapping_revision, membership_authority_version,
                     connection_authority_version, run_id, approved_by)
                SELECT :mapping, member.id, :organization, :connection, :externalGroup, :groupId, :namespace,
                       :role, :revision, member.authority_version, :connectionVersion, :run, :actor
                  FROM (SELECT id, authority_version FROM organization_membership
                         WHERE organization_id = :organization AND id = :membership
                           AND status = 'PROVISIONED' AND user_id IS NULL AND source_type = 'DIRECTORY'
                           AND starts_with(source_id, :connection || ':') AND authority_version = :memberVersion
                         FOR SHARE) member
                ON CONFLICT (mapping_id, membership_id) DO UPDATE
                   SET membership_authority_version = EXCLUDED.membership_authority_version,
                       connection_authority_version = EXCLUDED.connection_authority_version,
                       mapping_revision = EXCLUDED.mapping_revision, namespace_role = EXCLUDED.namespace_role,
                       run_id = EXCLUDED.run_id, approved_by = EXCLUDED.approved_by
                """, params().addValue("mapping", mapping.id()).addValue("organization", mapping.organizationId())
                .addValue("membership", approval.membershipId()).addValue("connection", mapping.connectionId())
                .addValue("externalGroup", mapping.externalGroupId()).addValue("groupId", groupId)
                .addValue("namespace", mapping.namespaceId()).addValue("role", mapping.namespaceRole().name())
                .addValue("revision", mapping.revision()).addValue("memberVersion", approval.membershipVersion())
                .addValue("connectionVersion", approval.connectionVersion()).addValue("run", runId)
                .addValue("actor", actor)) == 1;
    }

    @Override
    public void removeApproval(String mappingId, String membershipId) {
        jdbc.update("""
                DELETE FROM organization_namespace_entitlement_approval
                 WHERE mapping_id = :mapping AND membership_id = :membership
                """, params().addValue("mapping", mappingId).addValue("membership", membershipId));
    }

    @Override
    public void lockApprovalSource(String organizationId, String membershipId) {
        // Before the callback writes the membership, acquire the SCIM writer's outer lock.
        jdbc.query("""
                SELECT c.id FROM directory_connection c WHERE c.organization_id = :organization
                   AND EXISTS (SELECT 1 FROM organization_namespace_entitlement_approval a
                                WHERE a.organization_id = c.organization_id AND a.directory_connection_id = c.id
                                  AND a.membership_id = :membership)
                 ORDER BY c.id FOR SHARE OF c
                """, params().addValue("organization", organizationId).addValue("membership", membershipId),
                (org.springframework.jdbc.core.RowCallbackHandler) row -> {});
    }

    @Override
    public List<BoundApproval> findClaimableApprovals(String organizationId, String membershipId, String userId) {
        // Binding holds the organization and source locks. The edge FK also prevents resurrecting an
        // approval after leave/rejoin. Lock targets in ID order before materializing multiple grants.
        return jdbc.query("""
                SELECT a.mapping_id, a.directory_connection_id, a.external_group_id, a.namespace_id,
                       a.namespace_role, a.run_id, a.approved_by
                  FROM organization_namespace_entitlement_approval a
                  JOIN organization o ON o.id = a.organization_id AND o.status = 'ACTIVE'
                  JOIN organization_membership member ON member.organization_id = a.organization_id
                       AND member.id = a.membership_id AND member.user_id = :user AND member.status = 'ACTIVE'
                       AND member.source_type = 'DIRECTORY' AND starts_with(member.source_id, a.directory_connection_id || ':')
                       AND member.authority_version = a.membership_authority_version + 1
                  JOIN user_account account ON account.id = member.user_id AND account.status = 'ACTIVE'
                       AND account.merged_to_user_id IS NULL
                  JOIN organization_namespace_entitlement_mapping m ON m.id = a.mapping_id AND m.status = 'ACTIVE'
                       AND m.revision = a.mapping_revision AND m.namespace_role = a.namespace_role
                  JOIN organization_namespace_entitlement_run r ON r.id = a.run_id AND r.mapping_id = a.mapping_id
                       AND r.status = 'APPLIED' AND r.mapping_revision = a.mapping_revision
                  JOIN directory_connection c ON c.id = a.directory_connection_id AND c.status = 'ACTIVE'
                       AND c.protocol = 'SCIM_2_0' AND c.authority_version = a.connection_authority_version
                  JOIN directory_group g ON g.id = a.group_id AND g.external_id = a.external_group_id AND g.deleted_at IS NULL
                  JOIN namespace n ON n.id = a.namespace_id AND n.status = 'ACTIVE' AND n.type = 'TEAM'
                 WHERE a.organization_id = :organization AND a.membership_id = :membership
                 ORDER BY n.id, a.mapping_id FOR SHARE OF n FOR UPDATE OF a
                """, params().addValue("organization", organizationId).addValue("membership", membershipId)
                .addValue("user", userId), (row, index) -> new BoundApproval(
                row.getString("mapping_id"), row.getString("directory_connection_id"), row.getString("external_group_id"),
                row.getLong("namespace_id"), NamespaceRole.valueOf(row.getString("namespace_role")),
                row.getString("run_id"), row.getString("approved_by")));
    }

    @Override
    public List<Grant> findActiveGrantsByMapping(String mappingId) {
        return jdbc.query("""
                SELECT * FROM organization_namespace_entitlement_grant
                 WHERE mapping_id = :mapping AND status = 'ACTIVE'
                 ORDER BY user_id
                """, params().addValue("mapping", mappingId), GRANT);
    }

    @Override
    public List<UserGrant> findActiveUserGrants(String userId) {
        return jdbc.query("""
                SELECT g.namespace_id, g.namespace_role
                  FROM organization_namespace_entitlement_grant g
                  JOIN organization_membership membership
                    ON membership.organization_id = g.organization_id
                   AND membership.user_id = g.user_id
                   AND membership.status = 'ACTIVE'
                  JOIN organization organization
                    ON organization.id = g.organization_id
                   AND organization.status = 'ACTIVE'
                  JOIN user_account account
                    ON account.id = g.user_id
                   AND account.status = 'ACTIVE'
                   AND account.merged_to_user_id IS NULL
                 WHERE g.user_id = :user AND g.status = 'ACTIVE'
                """, params().addValue("user", userId), (row, index) ->
                new UserGrant(row.getLong("namespace_id"), NamespaceRole.valueOf(row.getString("namespace_role"))));
    }

    @Override
    public Optional<NamespaceRole> findActiveRoleGrant(Long namespaceId, String userId) {
        return jdbc.query("""
                SELECT g.namespace_role
                  FROM organization_namespace_entitlement_grant g
                  JOIN organization_membership membership
                    ON membership.organization_id = g.organization_id
                   AND membership.user_id = g.user_id
                   AND membership.status = 'ACTIVE'
                  JOIN organization organization
                    ON organization.id = g.organization_id
                   AND organization.status = 'ACTIVE'
                  JOIN user_account account
                    ON account.id = g.user_id
                   AND account.status = 'ACTIVE'
                   AND account.merged_to_user_id IS NULL
                 WHERE g.namespace_id = :namespace
                   AND g.user_id = :user
                   AND g.status = 'ACTIVE'
                 ORDER BY CASE g.namespace_role
                     WHEN 'OWNER' THEN 0 WHEN 'ADMIN' THEN 1 ELSE 2 END
                 LIMIT 1
                """, params().addValue("namespace", namespaceId).addValue("user", userId),
                (row, index) -> NamespaceRole.valueOf(row.getString("namespace_role")))
                .stream().findFirst();
    }

    @Override
    public Map<Long, NamespaceRole> findActiveRoleGrantsForUser(String userId) {
        Map<Long, NamespaceRole> result = new java.util.HashMap<>();
        findActiveUserGrants(userId).forEach(grant ->
                result.merge(grant.namespaceId(), grant.role(), (left, right) ->
                        left.ordinal() <= right.ordinal() ? left : right));
        return Map.copyOf(result);
    }

    @Override
    public Map<String, NamespaceRole> findActiveRoleGrantsForUsers(
            Long namespaceId, Collection<String> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Map<String, NamespaceRole> result = new java.util.HashMap<>();
        jdbc.query("""
                SELECT g.user_id, g.namespace_role
                  FROM organization_namespace_entitlement_grant g
                  JOIN organization_membership membership
                    ON membership.organization_id = g.organization_id
                   AND membership.user_id = g.user_id
                   AND membership.status = 'ACTIVE'
                  JOIN organization organization
                    ON organization.id = g.organization_id
                   AND organization.status = 'ACTIVE'
                  JOIN user_account account
                    ON account.id = g.user_id
                   AND account.status = 'ACTIVE'
                   AND account.merged_to_user_id IS NULL
                 WHERE g.namespace_id = :namespace
                   AND g.user_id IN (:users)
                   AND g.status = 'ACTIVE'
                """, params().addValue("namespace", namespaceId).addValue("users", userIds),
                (row, index) -> Map.entry(
                        row.getString("user_id"),
                        NamespaceRole.valueOf(row.getString("namespace_role"))))
                .forEach(entry -> {
                    result.merge(entry.getKey(), entry.getValue(), (left, right) ->
                            left.ordinal() <= right.ordinal() ? left : right);
                });
        return Map.copyOf(result);
    }

    @Override
    public Map<String, NamespaceRole> findActiveRoleGrantsForNamespace(Long namespaceId) {
        Map<String, NamespaceRole> result = new java.util.HashMap<>();
        jdbc.query("""
                SELECT g.user_id, g.namespace_role
                  FROM organization_namespace_entitlement_grant g
                  JOIN organization_membership membership
                    ON membership.organization_id = g.organization_id
                   AND membership.user_id = g.user_id
                   AND membership.status = 'ACTIVE'
                  JOIN organization organization
                    ON organization.id = g.organization_id
                   AND organization.status = 'ACTIVE'
                  JOIN user_account account
                    ON account.id = g.user_id
                   AND account.status = 'ACTIVE'
                   AND account.merged_to_user_id IS NULL
                 WHERE g.namespace_id = :namespace
                   AND g.status = 'ACTIVE'
                """, params().addValue("namespace", namespaceId),
                (row, index) -> Map.entry(
                        row.getString("user_id"),
                        NamespaceRole.valueOf(row.getString("namespace_role"))))
                .forEach(entry -> result.merge(
                        entry.getKey(),
                        entry.getValue(),
                        (left, right) -> left.ordinal() <= right.ordinal() ? left : right));
        return Map.copyOf(result);
    }

    @Override
    public Page<EffectiveNamespaceMember> searchMembers(Long namespaceId,
                                                        String excludedUserId,
                                                        String keyword,
                                                        Pageable pageable) {
        // Manual membership and active grants are one access model here: the union is paged in SQL
        // so a Namespace with many directory-granted users stays bounded.
        String effective = """
                SELECT member.user_id AS user_id, member.role AS role
                  FROM namespace_member member
                 WHERE member.namespace_id = :namespace
                   AND member.user_id <> :excluded
                UNION ALL
                SELECT grant_row.user_id AS user_id, grant_row.namespace_role AS role
                  FROM organization_namespace_entitlement_grant grant_row
                  JOIN organization_membership membership
                    ON membership.organization_id = grant_row.organization_id
                   AND membership.user_id = grant_row.user_id
                   AND membership.status = 'ACTIVE'
                  JOIN organization organization
                    ON organization.id = grant_row.organization_id
                   AND organization.status = 'ACTIVE'
                 WHERE grant_row.namespace_id = :namespace
                   AND grant_row.status = 'ACTIVE'
                   AND grant_row.user_id <> :excluded
                """;
        String ranked = "SELECT effective.user_id, MAX(CASE effective.role "
                + "WHEN 'OWNER' THEN 3 WHEN 'ADMIN' THEN 2 ELSE 1 END) AS role_rank "
                + "FROM (" + effective + ") effective GROUP BY effective.user_id";
        boolean hasKeyword = keyword != null && !keyword.isBlank();
        String filter = " WHERE account.status = 'ACTIVE'"
                + " AND account.system_account = false"
                + " AND account.merged_to_user_id IS NULL"
                + (hasKeyword ? " AND account.display_name ILIKE :like" : "");
        MapSqlParameterSource params = params()
                .addValue("namespace", namespaceId)
                .addValue("excluded", excludedUserId == null ? "" : excludedUserId)
                .addValue("limit", pageable.getPageSize())
                .addValue("offset", pageable.getOffset());
        if (hasKeyword) {
            params.addValue("like", "%" + keyword.trim() + "%");
        }
        Long total = jdbc.queryForObject(
                "SELECT count(*) FROM (" + ranked + ") ranked "
                        + "JOIN user_account account ON account.id = ranked.user_id " + filter,
                params, Long.class);
        java.util.List<EffectiveNamespaceMember> rows = jdbc.query(
                "SELECT ranked.user_id, ranked.role_rank, account.display_name, account.avatar_url "
                        + "FROM (" + ranked + ") ranked "
                        + "JOIN user_account account ON account.id = ranked.user_id " + filter
                        + " ORDER BY lower(account.display_name), ranked.user_id LIMIT :limit OFFSET :offset",
                params, (row, index) -> new EffectiveNamespaceMember(
                        row.getString("user_id"),
                        row.getString("display_name"),
                        row.getString("avatar_url"),
                        switch (row.getInt("role_rank")) {
                            case 3 -> NamespaceRole.OWNER;
                            case 2 -> NamespaceRole.ADMIN;
                            default -> NamespaceRole.MEMBER;
                        }));
        return new PageImpl<>(rows, pageable, total == null ? rows.size() : total);
    }

    @Override
    public boolean hasConfiguredMappingForNamespace(Long namespaceId) {
        Boolean exists = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1
                      FROM organization_namespace_entitlement_mapping
                     WHERE namespace_id = :namespace
                )
                """, params().addValue("namespace", namespaceId), Boolean.class);
        return Boolean.TRUE.equals(exists);
    }

    @Override
    public Grant upsertGrant(
            String id, String organizationId, String mappingId, String connectionId,
            String externalGroupId, Long namespaceId, String userId, NamespaceRole role, Instant now) {
        return jdbc.queryForObject("""
                INSERT INTO organization_namespace_entitlement_grant
                    (id, organization_id, mapping_id, directory_connection_id, external_group_id,
                     namespace_id, user_id, namespace_role, status, revision, created_at, updated_at)
                VALUES (:id, :organization, :mapping, :connection, :externalGroup, :namespace,
                        :user, :role, 'ACTIVE', 0, :now, :now)
                ON CONFLICT (mapping_id, user_id) DO UPDATE
                   SET namespace_role = EXCLUDED.namespace_role,
                       namespace_id = EXCLUDED.namespace_id,
                       status = 'ACTIVE',
                       revision = organization_namespace_entitlement_grant.revision + 1,
                       updated_at = EXCLUDED.updated_at
                RETURNING *
                """, params().addValue("id", id)
                .addValue("organization", organizationId)
                .addValue("mapping", mappingId)
                .addValue("connection", connectionId)
                .addValue("externalGroup", externalGroupId)
                .addValue("namespace", namespaceId)
                .addValue("user", userId)
                .addValue("role", role.name())
                .addValue("now", timestamp(now)), GRANT);
    }

    @Override
    public void revokeGrant(String mappingId, String userId, Instant now) {
        jdbc.update("""
                UPDATE organization_namespace_entitlement_grant
                   SET status = 'REVOKED', revision = revision + 1, updated_at = :now
                 WHERE mapping_id = :mapping AND user_id = :user AND status = 'ACTIVE'
                """, params().addValue("mapping", mappingId).addValue("user", userId)
                .addValue("now", timestamp(now)));
    }

    @Override
    public long namespaceRevision(Long namespaceId) {
        Long value = jdbc.queryForObject("""
                SELECT hashtextextended(
                    coalesce((SELECT type || ':' || status || ':' || extract(epoch FROM updated_at)::text
                                FROM namespace WHERE id = :namespace), 'missing')
                    || '|' ||
                    coalesce((SELECT string_agg(user_id || ':' || role || ':' ||
                                                extract(epoch FROM updated_at)::text, ',' ORDER BY user_id)
                                FROM namespace_member WHERE namespace_id = :namespace), '')
                    || '|' ||
                    coalesce((SELECT string_agg(mapping_id || ':' || user_id || ':' || namespace_role || ':' ||
                                                status || ':' || revision::text, ',' ORDER BY mapping_id, user_id)
                                FROM organization_namespace_entitlement_grant
                               WHERE namespace_id = :namespace), ''),
                    0)
                """, params().addValue("namespace", namespaceId), Long.class);
        return value == null ? 0L : value;
    }

    @Override
    public Run insertRun(
            String id, String organizationId, String mappingId, String status,
            long mappingRevision, String sourceRevision, long namespaceRevision,
            String changes, String result, String errorCode, Instant expiresAt,
            String actor, Instant now) {
        return jdbc.queryForObject("""
                INSERT INTO organization_namespace_entitlement_run
                    (id, organization_id, mapping_id, status, mapping_revision, source_revision,
                     namespace_revision, changes, result, error_code, expires_at, created_by, created_at)
                VALUES (:id, :organization, :mapping, :status, :mappingRevision, :sourceRevision,
                        :namespaceRevision, CAST(:changes AS jsonb), CAST(:result AS jsonb), :errorCode, :expiresAt,
                        :actor, :now)
                RETURNING *
                """, params().addValue("id", id)
                .addValue("organization", organizationId)
                .addValue("mapping", mappingId)
                .addValue("status", status)
                .addValue("mappingRevision", mappingRevision)
                .addValue("sourceRevision", sourceRevision)
                .addValue("namespaceRevision", namespaceRevision)
                .addValue("changes", changes)
                .addValue("result", result)
                .addValue("errorCode", errorCode)
                .addValue("expiresAt", expiresAt == null ? null : timestamp(expiresAt))
                .addValue("actor", actor)
                .addValue("now", timestamp(now)), RUN);
    }

    @Override
    public void updateRun(
            String organizationId,
            String mappingId,
            String runId,
            String status,
            String result,
            String errorCode,
            Instant appliedAt
    ) {
        jdbc.update("""
                UPDATE organization_namespace_entitlement_run
                   SET status = :status, result = CAST(:result AS jsonb), error_code = :errorCode,
                       applied_at = :appliedAt
                 WHERE organization_id = :organization AND mapping_id = :mapping AND id = :id
                """, params().addValue("organization", organizationId)
                .addValue("mapping", mappingId)
                .addValue("id", runId)
                .addValue("status", status)
                .addValue("result", result)
                .addValue("errorCode", errorCode)
                .addValue("appliedAt", appliedAt == null ? null : timestamp(appliedAt)));
    }

    @Override
    public Optional<Run> findRun(String organizationId, String mappingId, String runId) {
        return jdbc.query("""
                SELECT * FROM organization_namespace_entitlement_run
                 WHERE organization_id = :organization AND mapping_id = :mapping AND id = :id
                """, params().addValue("organization", organizationId)
                .addValue("mapping", mappingId)
                .addValue("id", runId), RUN).stream().findFirst();
    }

    @Override
    public List<Run> listRuns(String organizationId, String mappingId) {
        return jdbc.query("""
                SELECT * FROM organization_namespace_entitlement_run
                 WHERE organization_id = :organization AND mapping_id = :mapping
                 ORDER BY created_at DESC, id DESC LIMIT 50
                """, params().addValue("organization", organizationId)
                .addValue("mapping", mappingId), RUN);
    }

    @Override
    public String latestRunStatus(
            String organizationId, String mappingId, long mappingRevision
    ) {
        return jdbc.query("""
                SELECT CASE
                           WHEN mapping_revision = :mappingRevision
                                AND (status <> 'PREVIEWED' OR expires_at > now()) THEN status
                           ELSE 'PENDING_APPLY'
                       END AS effective_status
                  FROM organization_namespace_entitlement_run
                 WHERE organization_id = :organization AND mapping_id = :mapping
                 ORDER BY created_at DESC, id DESC LIMIT 1
                """, params().addValue("organization", organizationId)
                .addValue("mapping", mappingId)
                .addValue("mappingRevision", mappingRevision),
                (row, index) -> row.getString("effective_status"))
                .stream().findFirst().orElse(null);
    }

    private static MapSqlParameterSource params() {
        return new MapSqlParameterSource();
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant.atOffset(java.time.ZoneOffset.UTC);
    }

    private static Instant instant(java.sql.ResultSet row, String column) throws java.sql.SQLException {
        return row.getObject(column, OffsetDateTime.class).toInstant();
    }

    private static Instant nullableInstant(java.sql.ResultSet row, String column) throws java.sql.SQLException {
        OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
