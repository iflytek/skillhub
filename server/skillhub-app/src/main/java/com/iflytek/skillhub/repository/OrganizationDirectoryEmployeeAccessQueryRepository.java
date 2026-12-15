package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementGrantStatus;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementMappingStatus;
import com.iflytek.skillhub.dto.OrganizationDirectoryEmployeeAccessResponse.Group;
import com.iflytek.skillhub.repository.OrganizationDirectoryEmployeeQueryRepository.Member;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class OrganizationDirectoryEmployeeAccessQueryRepository {
    public record NamespaceEvidence(long id, String slug, String displayName, boolean activeTeam,
                                    NamespaceRole manualRole, DirectoryEvidence directory) {}

    public record DirectoryEvidence(String mappingId, String connectionId, String groupDisplayName,
                                    boolean groupExists, boolean currentGroupMember,
                                    NamespaceEntitlementMappingStatus mappingStatus, NamespaceRole role,
                                    NamespaceEntitlementGrantStatus grantStatus, NamespaceRole grantedRole,
                                    boolean firstLoginApprovalPending,
                                    String latestRunId, String latestRunStatus, boolean runRevisionChanged,
                                    Instant lastAppliedAt) {}

    private final NamedParameterJdbcTemplate jdbc;

    public OrganizationDirectoryEmployeeAccessQueryRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Group> groups(String organizationId, Member member) {
        return jdbc.query("""
                SELECT g.id, g.display_name
                  FROM directory_group_member gm
                  JOIN directory_group g ON g.organization_id = gm.organization_id
                       AND g.directory_connection_id = gm.directory_connection_id AND g.id = gm.group_id
                 WHERE gm.organization_id = :organizationId AND gm.directory_connection_id = :connectionId
                   AND gm.membership_id = :membershipId AND g.deleted_at IS NULL
                 ORDER BY lower(g.display_name), g.id
                """, scope(organizationId, member),
                (row, index) -> new Group(row.getString("id"), row.getString("display_name"), member.source()));
    }

    public List<NamespaceEvidence> namespaces(
            String organizationId, Member member, Set<Long> readableNamespaceIds, boolean superAdmin
    ) {
        if (!superAdmin && readableNamespaceIds.isEmpty()) {
            return List.of();
        }
        String readableTargets = superAdmin ? "" : " AND m.namespace_id IN (:readableNamespaceIds)";
        var params = scope(organizationId, member).addValue("readableNamespaceIds", readableNamespaceIds);
        return jdbc.query("""
                WITH scoped_mappings AS (
                    SELECT m.id, m.directory_connection_id, m.external_group_id, m.namespace_id,
                           m.status, m.namespace_role, m.revision
                      FROM organization_namespace_entitlement_mapping m
                     WHERE m.organization_id = :organizationId
                """ + readableTargets + """
                ), employee_mappings AS (
                    SELECT m.id AS mapping_id, m.directory_connection_id, m.namespace_id,
                           m.status AS mapping_status, m.namespace_role AS mapped_role, m.revision,
                           g.display_name AS group_display_name, g.id IS NOT NULL AS group_exists,
                           gm.membership_id IS NOT NULL AS current_group_member,
                           grant_row.status AS grant_status, grant_row.namespace_role AS granted_role,
                           EXISTS (
                               SELECT 1 FROM organization_namespace_entitlement_approval a
                               JOIN organization org ON org.id = a.organization_id AND org.status = 'ACTIVE'
                               JOIN organization_membership employee ON employee.organization_id = a.organization_id
                                    AND employee.id = a.membership_id AND employee.status = 'PROVISIONED'
                                    AND employee.user_id IS NULL AND employee.source_type = 'DIRECTORY'
                                    AND starts_with(employee.source_id, a.directory_connection_id || ':')
                                    AND employee.authority_version = a.membership_authority_version
                               JOIN directory_connection c ON c.organization_id = a.organization_id
                                    AND c.id = a.directory_connection_id AND c.protocol IN ('SCIM_2_0', 'LDAP')
                                    AND c.status = 'ACTIVE' AND c.authority_version = a.connection_authority_version
                               JOIN organization_namespace_entitlement_run r ON r.organization_id = a.organization_id
                                    AND r.id = a.run_id AND r.mapping_id = a.mapping_id AND r.status = 'APPLIED'
                                    AND r.mapping_revision = a.mapping_revision
                               WHERE a.organization_id = :organizationId AND a.mapping_id = m.id
                                 AND a.group_id = gm.group_id AND a.membership_id = gm.membership_id
                                 AND a.mapping_revision = m.revision AND a.namespace_role = m.namespace_role
                           ) AS first_login_approval_pending
                      FROM scoped_mappings m
                      LEFT JOIN directory_group g ON g.organization_id = :organizationId
                           AND g.directory_connection_id = m.directory_connection_id
                           AND g.external_id = m.external_group_id
                      LEFT JOIN directory_group_member gm ON gm.organization_id = :organizationId
                           AND gm.directory_connection_id = g.directory_connection_id AND gm.group_id = g.id
                           AND gm.membership_id = :membershipId AND (gm.directory_connection_id = :connectionId OR EXISTS (
                               SELECT 1 FROM ldap_sync_effective_person p WHERE p.organization_id = gm.organization_id
                                AND p.connection_id = gm.directory_connection_id AND p.membership_id = gm.membership_id))
                           AND g.deleted_at IS NULL
                      LEFT JOIN organization_namespace_entitlement_grant grant_row
                           ON grant_row.organization_id = :organizationId AND grant_row.mapping_id = m.id
                           AND grant_row.namespace_id = m.namespace_id AND grant_row.user_id = :userId
                     WHERE gm.membership_id IS NOT NULL OR grant_row.id IS NOT NULL
                ), manual_roles AS (
                    SELECT nm.namespace_id, nm.role FROM namespace_member nm
                     WHERE nm.user_id = :userId
                       AND EXISTS (SELECT 1 FROM scoped_mappings m WHERE m.namespace_id = nm.namespace_id)
                ), employee_namespaces AS (
                    SELECT namespace_id FROM employee_mappings
                    UNION SELECT namespace_id FROM manual_roles
                )
                SELECT n.id, n.slug, n.display_name, n.status = 'ACTIVE' AND n.type = 'TEAM' AS active_team,
                       manual.role AS manual_role, m.*, latest.id AS latest_run_id,
                       latest.status AS latest_run_status, latest.mapping_revision <> m.revision AS run_revision_changed,
                       successful.last_applied_at
                  FROM employee_namespaces target
                  JOIN namespace n ON n.id = target.namespace_id
                  LEFT JOIN manual_roles manual ON manual.namespace_id = target.namespace_id
                  LEFT JOIN employee_mappings m ON m.namespace_id = target.namespace_id
                  LEFT JOIN LATERAL (
                      SELECT id, status, mapping_revision FROM organization_namespace_entitlement_run
                       WHERE organization_id = :organizationId AND mapping_id = m.mapping_id
                       ORDER BY created_at DESC, id DESC LIMIT 1
                  ) latest ON TRUE
                  LEFT JOIN LATERAL (
                      SELECT MAX(applied_at) AS last_applied_at FROM organization_namespace_entitlement_run
                       WHERE organization_id = :organizationId AND mapping_id = m.mapping_id AND status = 'APPLIED'
                  ) successful ON TRUE
                 ORDER BY n.slug, lower(m.group_display_name), m.mapping_id
                """, params, (row, index) -> new NamespaceEvidence(
                        row.getLong("id"), row.getString("slug"), row.getString("display_name"),
                        row.getBoolean("active_team"), enumValue(row, "manual_role", NamespaceRole.class),
                        directoryEvidence(row)));
    }

    private static MapSqlParameterSource scope(String organizationId, Member member) {
        return new MapSqlParameterSource("organizationId", organizationId)
                .addValue("connectionId", member.directoryConnectionId())
                .addValue("membershipId", member.membershipId())
                .addValue("userId", member.userId(), Types.VARCHAR);
    }

    private static DirectoryEvidence directoryEvidence(ResultSet row) throws SQLException {
        String mappingId = row.getString("mapping_id");
        if (mappingId == null) {
            return null;
        }
        OffsetDateTime appliedAt = row.getObject("last_applied_at", OffsetDateTime.class);
        return new DirectoryEvidence(mappingId, row.getString("directory_connection_id"),
                row.getString("group_display_name"), row.getBoolean("group_exists"),
                row.getBoolean("current_group_member"),
                enumValue(row, "mapping_status", NamespaceEntitlementMappingStatus.class),
                enumValue(row, "mapped_role", NamespaceRole.class),
                enumValue(row, "grant_status", NamespaceEntitlementGrantStatus.class),
                enumValue(row, "granted_role", NamespaceRole.class),
                row.getBoolean("first_login_approval_pending"),
                row.getString("latest_run_id"), row.getString("latest_run_status"), row.getBoolean("run_revision_changed"),
                appliedAt == null ? null : appliedAt.toInstant());
    }

    private static <E extends Enum<E>> E enumValue(ResultSet row, String column, Class<E> type) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : Enum.valueOf(type, value);
    }
}
