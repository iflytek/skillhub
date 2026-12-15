package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.organization.DirectoryGroup;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Tenant-scoped SQL keeps membership reads batched and user removal atomic across groups. */
@Repository
public class JdbcDirectoryGroupRepository implements DirectoryGroupRepository {

    private static final String SCOPE =
            "organization_id = :organization AND directory_connection_id = :connection";
    private static final RowMapper<DirectoryGroup> GROUP = (row, index) -> new DirectoryGroup(
            row.getString("id"), row.getString("external_id"), row.getString("display_name"),
            row.getLong("revision"), row.getObject("created_at", OffsetDateTime.class).toInstant(),
            row.getObject("updated_at", OffsetDateTime.class).toInstant(),
            row.getTimestamp("deleted_at") != null);

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcDirectoryGroupRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<DirectoryGroup> find(Scope scope, String id) {
        return jdbc.query("SELECT * FROM directory_group WHERE " + SCOPE + " AND id = :id",
                params(scope).addValue("id", id), GROUP).stream().findFirst();
    }

    @Override
    public Optional<DirectoryGroup> findByExternalId(Scope scope, String externalId) {
        return jdbc.query("SELECT * FROM directory_group WHERE " + SCOPE + " AND external_id = :externalId",
                params(scope).addValue("externalId", externalId), GROUP).stream().findFirst();
    }

    @Override
    public Page list(Scope scope, Filter filter, int offset, int count) {
        String where = SCOPE + " AND deleted_at IS NULL";
        var params = params(scope).addValue("offset", offset).addValue("count", count);
        if (filter.externalId() != null) {
            where += " AND external_id = :externalId";
            params.addValue("externalId", filter.externalId());
        }
        if (filter.displayName() != null) {
            where += " AND lower(display_name) = lower(:displayName)";
            params.addValue("displayName", filter.displayName());
        }
        long total = jdbc.queryForObject("SELECT count(*) FROM directory_group WHERE " + where, params, Long.class);
        var groups = count == 0 || offset >= total ? List.<DirectoryGroup>of() : jdbc.query(
                "SELECT * FROM directory_group WHERE " + where + " ORDER BY id LIMIT :count OFFSET :offset",
                params, GROUP);
        return new Page(total, groups);
    }

    @Override
    public Map<String, List<String>> members(Scope scope, Collection<String> groupIds) {
        if (groupIds.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> result = new HashMap<>();
        jdbc.query("SELECT group_id, membership_id FROM directory_group_member WHERE "
                        + SCOPE + " AND group_id IN (:ids) ORDER BY group_id, membership_id",
                params(scope).addValue("ids", groupIds), row -> {
                    result.computeIfAbsent(row.getString("group_id"), key -> new ArrayList<>())
                            .add(row.getString("membership_id"));
                });
        return result;
    }

    @Override
    public Set<String> eligibleMembers(Scope scope, Set<String> membershipIds) {
        if (membershipIds.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbc.queryForList("""
                SELECT id FROM organization_membership
                 WHERE organization_id = :organization AND source_type = 'DIRECTORY'
                   AND starts_with(source_id, :prefix) AND status <> 'DEPROVISIONED'
                   AND id IN (:ids)
                """, params(scope).addValue("prefix", scope.connectionId() + ":")
                .addValue("ids", membershipIds), String.class));
    }

    @Override
    public List<String> ldapProjectionMembers(Scope scope, String groupId, boolean lock) {
        return jdbc.queryForList("""
                SELECT m.id FROM directory_group_member e
                  JOIN organization_membership m ON m.organization_id = e.organization_id AND m.id = e.membership_id
                  JOIN ldap_sync_effective_person p ON p.organization_id = e.organization_id
                       AND p.connection_id = e.directory_connection_id AND p.membership_id = m.id
                 WHERE e.organization_id = :organization AND e.directory_connection_id = :connection AND e.group_id = :group
                 ORDER BY m.id
                """ + (lock ? " FOR SHARE OF m" : ""), params(scope).addValue("group", groupId), String.class);
    }

    @Override
    public DirectoryGroup insert(Scope scope, String id, String externalId, String displayName) {
        return jdbc.queryForObject("""
                INSERT INTO directory_group
                    (organization_id, directory_connection_id, id, external_id, display_name, created_at, updated_at)
                VALUES (:organization, :connection, :id, :externalId, :displayName, now(), now())
                RETURNING *
                """, params(scope).addValue("id", id).addValue("externalId", externalId)
                .addValue("displayName", displayName), GROUP);
    }

    @Override
    public DirectoryGroup update(Scope scope, String id, String displayName, boolean delete) {
        return jdbc.queryForObject("""
                UPDATE directory_group SET display_name = :displayName, revision = revision + 1,
                    updated_at = greatest(updated_at, statement_timestamp()),
                    deleted_at = CASE WHEN :delete THEN statement_timestamp() ELSE NULL END
                WHERE \s""" + SCOPE + " AND id = :id RETURNING *",
                params(scope).addValue("id", id).addValue("displayName", displayName)
                        .addValue("delete", delete), GROUP);
    }

    @Override
    public void changeMembers(Scope scope, String groupId, Set<String> added, Set<String> removed) {
        if (!removed.isEmpty()) {
            jdbc.update("DELETE FROM directory_group_member WHERE " + SCOPE
                            + " AND group_id = :groupId AND membership_id IN (:ids)",
                    params(scope).addValue("groupId", groupId).addValue("ids", removed));
        }
        if (!added.isEmpty()) {
            jdbc.batchUpdate("""
                    INSERT INTO directory_group_member
                        (organization_id, directory_connection_id, group_id, membership_id)
                    VALUES (:organization, :connection, :groupId, :memberId)
                    """, added.stream().map(id -> params(scope).addValue("groupId", groupId)
                    .addValue("memberId", id)).toArray(MapSqlParameterSource[]::new));
        }
    }

    @Override
    public void removeUserFromGroups(Scope scope, String membershipId) {
        jdbc.update("""
                WITH removed AS (
                    DELETE FROM directory_group_member
                    WHERE organization_id = :organization AND directory_connection_id = :connection
                      AND membership_id = :memberId
                    RETURNING group_id
                )
                UPDATE directory_group SET revision = revision + 1,
                    updated_at = greatest(updated_at, statement_timestamp())
                WHERE organization_id = :organization AND directory_connection_id = :connection
                  AND id IN (SELECT group_id FROM removed)
                """, params(scope).addValue("memberId", membershipId));
    }

    private static MapSqlParameterSource params(Scope scope) {
        return new MapSqlParameterSource("organization", scope.organizationId())
                .addValue("connection", scope.connectionId());
    }
}
