package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.Audience;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.ImpactAction;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.NamespaceEnrollmentAuditResponse;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.NamespaceEnrollmentGrantResponse;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.NamespaceEnrollmentSourceResponse;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.NamespaceEnrollmentTargetResponse;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.EnrollmentOrigin;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.NamespaceEnrollmentWorkResponse;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.GrantSource;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.GrantStatus;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.PolicyStatus;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.SourceKind;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** PostgreSQL projections and row locks for enrollment management and its audit history. */
@Repository
public class NamespaceEnrollmentPolicyRepository {
    private static final String POLICY_SCOPE = " organization_id IS NOT DISTINCT FROM CAST(:organizationId AS varchar) ";
    private static final String TARGET_SCOPE = """
            FROM namespace n WHERE n.type = 'TEAM' AND n.status = 'ACTIVE'
              AND (:deployment OR EXISTS (SELECT 1 FROM namespace_member m
                   WHERE m.namespace_id = n.id AND m.user_id = :actor AND m.role = 'OWNER'))
              AND (n.slug ILIKE :query ESCAPE '!' OR n.display_name ILIKE :query ESCAPE '!')
            """;
    private static final String GRANT_COLUMNS = """
            SELECT g.*, p.revision AS policy_revision, (e.id IS NOT NULL) AS effective
              FROM namespace_enrollment_grant g
              JOIN namespace_enrollment_policy p ON p.id = g.policy_id
              LEFT JOIN namespace_enrollment_effective_grant e ON e.id = g.id
            """;
    private static final String WORK_COLUMNS = """
            SELECT w.*, f.user_id, (w.state = 'FAILED' AND p.status = 'ENABLED' AND p.revision = w.revision
                       AND p.enabled_at <= f.occurred_at AND f.occurred_at >= gate.changed_at AND gate.enabled
                       AND f.automatic_eligible AND n.id IS NOT NULL) AS retryable
              FROM namespace_enrollment_work w JOIN namespace_enrollment_fact f ON f.id = w.fact_id
              JOIN namespace_enrollment_policy p ON p.id = w.policy_id
              JOIN namespace_enrollment_gate gate ON gate.id = 1
              LEFT JOIN namespace n ON n.id = w.namespace_id AND n.type = 'TEAM' AND n.status = 'ACTIVE'
            """;
    private static final RowMapper<NamespaceEnrollmentWorkResponse> WORK = (row, index) ->
            new NamespaceEnrollmentWorkResponse(row.getLong("id"), row.getString("user_id"), row.getLong("namespace_id"),
                    row.getLong("revision"), row.getString("state"), row.getString("failure_code"), row.getInt("attempt_count"),
                    row.getBoolean("retryable"));
    private static final RowMapper<Policy> POLICY = (row, index) -> new Policy(row.getLong("id"),
            row.getLong("revision"), row.getString("organization_id"), Audience.valueOf(row.getString("scope")),
            switch (row.getString("status")) {
                case "ENABLED" -> PolicyStatus.ACTIVE;
                default -> PolicyStatus.valueOf(row.getString("status"));
            }, instant(row, "enabled_at"), row.getObject("predecessor_policy_id", Long.class),
            row.getObject("predecessor_policy_revision", Long.class));
    private static final RowMapper<NamespaceEnrollmentGrantResponse> GRANT = (row, index) ->
            new NamespaceEnrollmentGrantResponse(row.getLong("id"), row.getLong("policy_id"), row.getString("user_id"),
                    row.getLong("namespace_id"), row.getLong("revision"), row.getLong("policy_revision"), GrantSource.DEFAULT_ENROLLMENT,
                    EnrollmentOrigin.valueOf(row.getString("origin")), row.getTimestamp("terminated_at") != null
                            ? GrantStatus.REVOKED : row.getBoolean("effective") ? GrantStatus.EFFECTIVE : GrantStatus.SUSPENDED,
                    instant(row, "granted_at"), instant(row, "terminated_at"));

    private final NamedParameterJdbcTemplate jdbc;

    public NamespaceEnrollmentPolicyRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean hasAuthority(String organizationId, String actor, boolean lock) {
        var params = new MapSqlParameterSource("actor", actor).addValue("organizationId", organizationId);
        String account = "u.id = :actor AND u.status = 'ACTIVE' AND NOT u.system_account AND u.merged_to_user_id IS NULL";
        if (organizationId == null) {
            return !jdbc.queryForList("""
                    SELECT u.id FROM user_account u
                    JOIN user_role_binding b ON b.user_id = u.id JOIN role r ON r.id = b.role_id
                    WHERE r.code = 'SUPER_ADMIN' AND
                    """ + account + (lock ? " FOR SHARE OF u, b, r" : ""), params, String.class).isEmpty();
        }
        return !jdbc.queryForList("""
                SELECT u.id FROM user_account u
                JOIN organization_membership m ON m.user_id = u.id AND m.status = 'ACTIVE'
                JOIN organization o ON o.id = m.organization_id AND o.status = 'ACTIVE'
                JOIN organization_role_binding b ON b.organization_id = o.id AND b.user_id = u.id
                WHERE o.id = :organizationId AND b.role = 'ORG_OWNER' AND b.status = 'ACTIVE' AND
                """ + account + (lock ? " FOR SHARE OF u, o, m, b" : ""), params, String.class).isEmpty();
    }

    public List<Policy> policies(String organizationId) {
        return jdbc.query("SELECT * FROM namespace_enrollment_policy WHERE" + POLICY_SCOPE + "ORDER BY id DESC",
                new MapSqlParameterSource("organizationId", organizationId), POLICY);
    }

    public Optional<Policy> policy(String organizationId, long id, boolean lock) {
        return jdbc.query("SELECT * FROM namespace_enrollment_policy WHERE id = :id AND" + POLICY_SCOPE
                        + (lock ? "FOR NO KEY UPDATE" : ""),
                new MapSqlParameterSource("id", id).addValue("organizationId", organizationId), POLICY).stream().findFirst();
    }

    public Policy insertPolicy(String organizationId, Audience audience, Instant now, Long predecessorId,
                               Long predecessorVersion) {
        return jdbc.query("""
                INSERT INTO namespace_enrollment_policy (organization_id, scope, status, revision, created_at, updated_at,
                    predecessor_policy_id, predecessor_policy_revision)
                VALUES (:organizationId, :scope, 'DRAFT', 1, :now, :now, :predecessor, :predecessorVersion) RETURNING *
                """, new MapSqlParameterSource("organizationId", organizationId).addValue("scope", audience.name())
                        .addValue("now", timestamp(now)).addValue("predecessor", predecessorId)
                        .addValue("predecessorVersion", predecessorVersion), POLICY).getFirst();
    }

    public boolean isArchivedPredecessor(String organizationId, long id, long version) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM namespace_enrollment_policy WHERE id = :id AND revision = :revision
                     AND status = 'ARCHIVED' AND scope = 'ORGANIZATION' AND organization_id = :organization)
                """, Map.of("id", id, "revision", version, "organization", organizationId), Boolean.class));
    }

    public List<Long> replacementTargetIds(long policyId) {
        return jdbc.queryForList("""
                SELECT namespace_id FROM namespace_enrollment_replacement_target
                 WHERE policy_id = :policy ORDER BY namespace_id
                """, Map.of("policy", policyId), Long.class);
    }

    public void transition(long policyId, PolicyStatus status, Instant enabledAt, Instant now) {
        jdbc.update("""
                UPDATE namespace_enrollment_policy SET status = :status, revision = revision + 1,
                    enabled_at = :enabledAt, updated_at = :now WHERE id = :id
                """, new MapSqlParameterSource("id", policyId).addValue("status", status == PolicyStatus.ACTIVE ? "ENABLED" : status.name())
                .addValue("enabledAt", timestamp(enabledAt)).addValue("now", timestamp(now)));
    }

    public List<NamespaceEnrollmentTargetResponse> targets(long policyId, boolean history) {
        return jdbc.query("""
                SELECT n.id, n.slug, n.display_name FROM namespace_enrollment_target t
                  JOIN namespace n ON n.id = t.namespace_id WHERE t.policy_id = :id
                """ + (history ? "" : " AND t.removed_at IS NULL") + " ORDER BY n.id", Map.of("id", policyId),
                (row, index) -> target(row));
    }

    public List<Long> configuredTargetIds(long policyId) {
        return targetIds(policyId, false);
    }

    public List<Long> historicalTargetIds(long policyId) {
        return targetIds(policyId, true);
    }

    private List<Long> targetIds(long policyId, boolean includeRemoved) {
        return jdbc.queryForList("""
                SELECT namespace_id FROM namespace_enrollment_target
                WHERE policy_id = :id
                """ + (includeRemoved ? "" : " AND removed_at IS NULL") + " ORDER BY namespace_id",
                Map.of("id", policyId), Long.class);
    }

    public Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Map.of(), (row, index) -> row.getTimestamp(1).toInstant());
    }

    public List<TargetAuthority> authorities(Collection<Long> targets, String actor, boolean lock) {
        if (targets.isEmpty()) {
            return List.of();
        }
        return jdbc.query("""
                SELECT n.id, n.type, n.status, EXISTS (SELECT 1 FROM namespace_member m
                    WHERE m.namespace_id = n.id AND m.user_id = :actor AND m.role = 'OWNER') AS owned
                FROM namespace n WHERE n.id IN (:targets) ORDER BY n.id
                """ + (lock ? " FOR UPDATE OF n" : ""), Map.of("targets", targets, "actor", actor),
                (row, index) -> new TargetAuthority(row.getLong("id"), "TEAM".equals(row.getString("type")),
                        "ACTIVE".equals(row.getString("status")), row.getBoolean("owned")));
    }

    public boolean conflicts(long policyId, Collection<Long> targets) {
        return !targets.isEmpty() && Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM namespace_enrollment_target
                    WHERE namespace_id IN (:targets) AND policy_id <> :id AND claimed AND removed_at IS NULL)
                """, Map.of("id", policyId, "targets", targets), Boolean.class));
    }

    public void replaceTargets(long id, Collection<Long> current, Collection<Long> desired, boolean claimed, Instant now) {
        List<Long> removed = current.stream().filter(target -> !desired.contains(target)).toList();
        if (!removed.isEmpty()) {
            jdbc.update("""
                    UPDATE namespace_enrollment_target SET removed_at = :now, claimed = false
                        WHERE policy_id = :id AND namespace_id IN (:removed)
                    """, Map.of("id", id, "removed", removed, "now", timestamp(now)));
        }
        for (long target : desired) {
            jdbc.update("""
                    INSERT INTO namespace_enrollment_target (policy_id, namespace_id, claimed)
                    VALUES (:id, :target, :claimed) ON CONFLICT (policy_id, namespace_id)
                    DO UPDATE SET claimed = EXCLUDED.claimed, removed_at = NULL
                    """, Map.of("id", id, "target", target, "claimed", claimed));
        }
    }

    public List<String> sourceKeys(long id) {
        return jdbc.queryForList("SELECT source_key FROM namespace_enrollment_source WHERE policy_id = :id ORDER BY source_key",
                Map.of("id", id), String.class);
    }

    public List<NamespaceEnrollmentSourceResponse> enterpriseSources() {
        return jdbc.query("""
                SELECT c.id, c.display_name FROM login_connection c
                    JOIN organization o ON o.id = c.organization_id AND o.status = 'ACTIVE'
                 WHERE c.adapter_key = 'oidc-standard' AND c.active_revision_id IS NOT NULL AND c.status = 'ACTIVE'
                 ORDER BY c.display_name, c.id
                """, (row, index) -> new NamespaceEnrollmentSourceResponse("enterprise:" + row.getString("id"),
                row.getString("display_name"), SourceKind.ENTERPRISE));
    }

    public void replaceSources(long id, Collection<String> keys) {
        jdbc.update("DELETE FROM namespace_enrollment_source WHERE policy_id = :id", Map.of("id", id));
        for (String key : keys) {
            jdbc.update("INSERT INTO namespace_enrollment_source (policy_id, source_key) VALUES (:id, :key)",
                    Map.of("id", id, "key", key));
        }
    }

    public Page<NamespaceEnrollmentTargetResponse> searchTargets(String query, String actor, boolean deployment, int page, int size) {
        String escaped = query == null ? "" : query.strip().replace("!", "!!").replace("%", "!%").replace("_", "!_");
        var params = page(page, size).addValue("query", "%" + escaped + "%").addValue("actor", actor)
                .addValue("deployment", deployment);
        long total = jdbc.queryForObject("SELECT count(*) " + TARGET_SCOPE, params, Long.class);
        var items = jdbc.query("SELECT n.id, n.slug, n.display_name " + TARGET_SCOPE
                        + " ORDER BY lower(n.slug), n.id LIMIT :size OFFSET :offset", params,
                (row, index) -> target(row));
        return new Page<>(items, total);
    }

    public Impact impact(long id, Collection<Long> targets, Collection<String> sources, boolean archive) {
        var params = new MapSqlParameterSource("id", id).addValue("archive", archive)
                .addValue("targets", targets).addValue("sources", sources);
        String affected = """
                SELECT id, user_id FROM namespace_enrollment_grant WHERE policy_id = :id AND terminated_at IS NULL
                 AND (:archive
                """ + (targets.isEmpty() ? "" : " OR namespace_id IN (:targets)")
                + (sources.isEmpty() ? "" : " OR source_key IN (:sources)") + ") ORDER BY id FOR UPDATE";
        return jdbc.queryForObject("WITH affected AS MATERIALIZED (" + affected + ") " + """
                SELECT count(DISTINCT user_id) AS accounts, count(*) AS grants,
                       md5(coalesce(string_agg(id::text, ',' ORDER BY id), '')) AS fingerprint FROM affected
                """, params, (row, index) -> new Impact(row.getLong("accounts"), row.getLong("grants"), row.getString("fingerprint")));
    }

    public void saveImpactPreview(ImpactPreview preview) {
        jdbc.update("""
                INSERT INTO namespace_enrollment_impact_preview
                    (id, policy_id, revision, actor_id, action, target_ids, source_keys, expires_at, affected_grants, affected_fingerprint)
                VALUES (:previewId, :policyId, :revision, :actor, :action, ARRAY[ :targets ]::bigint[],
                    ARRAY[ :sources ]::text[], :expiresAt, :grants, :fingerprint)
                """.replace(" :targets ", preview.targets().isEmpty() ? "" : " :targets ")
                .replace(" :sources ", preview.sources().isEmpty() ? "" : " :sources "),
                new MapSqlParameterSource("previewId", preview.id()).addValue("policyId", preview.policyId())
                        .addValue("revision", preview.version()).addValue("actor", preview.actor())
                        .addValue("action", preview.action().name()).addValue("targets", preview.targets())
                        .addValue("sources", preview.sources()).addValue("expiresAt", timestamp(preview.expiresAt()))
                        .addValue("grants", preview.grants()).addValue("fingerprint", preview.fingerprint()));
    }

    public Optional<ImpactPreview> impactPreview(long id, UUID previewId, String actor) {
        return jdbc.query("""
                SELECT * FROM namespace_enrollment_impact_preview
                WHERE id = :previewId AND policy_id = :policyId AND actor_id = :actor FOR UPDATE
                """, Map.of("previewId", previewId, "policyId", id, "actor", actor),
                (row, index) -> new ImpactPreview(row.getObject("id", UUID.class), row.getLong("policy_id"),
                        row.getLong("revision"), row.getString("actor_id"), ImpactAction.valueOf(row.getString("action")),
                        Arrays.asList((Long[]) row.getArray("target_ids").getArray()),
                        Arrays.asList((String[]) row.getArray("source_keys").getArray()), instant(row, "expires_at"),
                        instant(row, "consumed_at"), row.getLong("affected_grants"), row.getString("affected_fingerprint")))
                .stream().findFirst();
    }

    public void consumeImpactPreview(UUID id, Instant now) {
        jdbc.update("UPDATE namespace_enrollment_impact_preview SET consumed_at = :now WHERE id = :id",
                Map.of("id", id, "now", timestamp(now)));
    }

    public Optional<NamespaceEnrollmentGrantResponse> grant(long policyId, long grantId) {
        return jdbc.query(GRANT_COLUMNS + " WHERE g.policy_id = :id AND g.id = :grantId",
                Map.of("id", policyId, "grantId", grantId), GRANT).stream().findFirst();
    }

    public Page<NamespaceEnrollmentGrantResponse> grants(long id, String actor, boolean deployment,
            Long namespaceId, String userId, int page, int size) {
        String where = " WHERE g.policy_id = :id"
                + (namespaceId == null ? "" : " AND g.namespace_id = :namespaceId")
                + (userId == null ? "" : " AND g.user_id = :userId")
                + (deployment ? "" : " " + """
                    AND EXISTS (SELECT 1 FROM namespace_member m WHERE m.namespace_id = g.namespace_id
                             AND m.user_id = :actor AND m.role = 'OWNER')
                    """);
        var params = page(page, size).addValue("id", id).addValue("actor", actor)
                .addValue("namespaceId", namespaceId).addValue("userId", userId);
        long count = jdbc.queryForObject("SELECT count(*) FROM namespace_enrollment_grant g" + where, params, Long.class);
        List<NamespaceEnrollmentGrantResponse> items = jdbc.query(GRANT_COLUMNS + where
                + " ORDER BY g.id DESC LIMIT :size OFFSET :offset", params, GRANT);
        return new Page<>(items, count);
    }

    public Optional<Long> teamId(String slug) {
        return jdbc.queryForList("SELECT id FROM namespace WHERE slug = :slug AND type = 'TEAM'",
                Map.of("slug", slug), Long.class).stream().findFirst();
    }

    public String manualRole(long namespaceId, String userId) {
        return jdbc.queryForList("SELECT role FROM namespace_member WHERE namespace_id = :id AND user_id = :user",
                Map.of("id", namespaceId, "user", userId), String.class).stream().findFirst().orElse(null);
    }

    public Page<NamespaceEnrollmentAuditResponse> audit(long policyId, String userId, Long namespaceId,
            String sourceKey, String action, Long revision, String result, int page, int size) {
        String from = """
                FROM audit_log WHERE ((target_type = 'NAMESPACE_ENROLLMENT_POLICY' AND target_id = :id)
                   OR (target_type = 'NAMESPACE_ENROLLMENT_GRANT' AND detail_json ->> 'policyId' = CAST(:id AS text)))
                """ + (userId == null ? "" : """
                AND (detail_json ->> 'userId' = :userId OR jsonb_exists(detail_json -> 'reapprovedUserIds', :userId))
                """) + (namespaceId == null ? "" : """
                AND (detail_json ->> 'namespaceId' = CAST(:namespaceId AS text)
                    OR (detail_json -> 'namespaceIds') @> jsonb_build_array(CAST(:namespaceId AS bigint))
                    OR (detail_json -> 'removedNamespaceIds') @> jsonb_build_array(CAST(:namespaceId AS bigint)))
                """) + (sourceKey == null ? "" : """
                AND (detail_json ->> 'sourceKey' = :sourceKey OR jsonb_exists(detail_json -> 'sourceIds', :sourceKey)
                    OR jsonb_exists(detail_json -> 'removedSourceIds', :sourceKey))
                """) + (action == null ? "" : " AND action = :action ")
                + (revision == null ? "" : " AND detail_json ->> 'revision' = CAST(:revision AS text) ")
                + (result == null ? "" : " AND result = :result ");
        var params = page(page, size).addValue("id", policyId).addValue("userId", userId)
                .addValue("namespaceId", namespaceId).addValue("sourceKey", sourceKey).addValue("action", action)
                .addValue("revision", revision).addValue("result", result);
        long total = jdbc.queryForObject("SELECT count(*) " + from, params, Long.class);
        return new Page<>(jdbc.query("SELECT id, action, result, actor_user_id, created_at, detail_json::text " + from
                        + "ORDER BY id DESC LIMIT :size OFFSET :offset", params,
                (row, index) -> new NamespaceEnrollmentAuditResponse(row.getLong("id"), row.getString("action"),
                        row.getString("result"), row.getString("actor_user_id"), instant(row, "created_at"), row.getString("detail_json"))), total);
    }

    public Optional<NamespaceEnrollmentWorkResponse> work(long policyId, long workId) {
        return jdbc.query(WORK_COLUMNS + " WHERE w.policy_id = :id AND w.id = :workId",
                Map.of("id", policyId, "workId", workId), WORK).stream().findFirst();
    }

    public Page<NamespaceEnrollmentWorkResponse> work(long id, String actor, boolean deployment, int page, int size) {
        String where = " WHERE w.policy_id = :id " + (deployment ? "" : """
                AND EXISTS (SELECT 1 FROM namespace_member m WHERE m.namespace_id = w.namespace_id
                         AND m.user_id = :actor AND m.role = 'OWNER')
                """);
        var params = page(page, size).addValue("id", id).addValue("actor", actor);
        long total = jdbc.queryForObject("SELECT count(*) FROM namespace_enrollment_work w" + where, params, Long.class);
        return new Page<>(jdbc.query(WORK_COLUMNS + where + " ORDER BY w.id DESC LIMIT :size OFFSET :offset", params, WORK), total);
    }

    public boolean organizationSubject(String organizationId, String userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM organization_membership WHERE organization_id = :org AND user_id = :userId)
                """, Map.of("org", organizationId, "userId", userId), Boolean.class));
    }

    public static MapSqlParameterSource page(int page, int size) {
        return new MapSqlParameterSource("size", size).addValue("offset", (long) page * size);
    }

    public static OffsetDateTime timestamp(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    public static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static NamespaceEnrollmentTargetResponse target(ResultSet row) throws SQLException {
        return new NamespaceEnrollmentTargetResponse(row.getLong("id"), row.getString("slug"), row.getString("display_name"));
    }

    public record Policy(long id, long version, String organizationId, Audience audience, PolicyStatus status, Instant enabledAt,
                         Long predecessorPolicyId, Long predecessorPolicyVersion) {}
    public record TargetAuthority(long id, boolean team, boolean active, boolean owned) {}
    public record Impact(long accounts, long grants, String fingerprint) {}
    public record ImpactPreview(UUID id, long policyId, long version, String actor, ImpactAction action, List<Long> targets,
            List<String> sources, Instant expiresAt, Instant consumedAt, long grants, String fingerprint) {}
    public record Page<T>(List<T> items, long total) {}
}
