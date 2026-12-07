package com.iflytek.skillhub.repository;

import static com.iflytek.skillhub.repository.NamespaceEnrollmentPolicyRepository.instant;
import static com.iflytek.skillhub.repository.NamespaceEnrollmentPolicyRepository.page;
import static com.iflytek.skillhub.repository.NamespaceEnrollmentPolicyRepository.timestamp;

import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.Audience;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.ItemStatus;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.NamespaceEnrollmentBackfillItemResponse;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.RunStatus;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.Selection;
import com.iflytek.skillhub.repository.NamespaceEnrollmentPolicyRepository.Page;
import com.iflytek.skillhub.repository.NamespaceEnrollmentPolicyRepository.Policy;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Set-based snapshots and a persistent, independently committed queue for backfill items. */
@Repository
public class NamespaceEnrollmentBackfillRepository {
    private static final String RUN_FROM = """
            FROM namespace_enrollment_backfill_run r
              JOIN namespace_enrollment_backfill_preview p ON p.id = r.preview_id
            """;
    private static final String RUN_COLUMNS = """
            SELECT r.id AS run_id, r.created_at AS run_created_at, r.updated_at AS run_updated_at,
                   r.status AS run_status, r.stop_reason, p.*
            """;
    private static final String RUN_COUNTS = """
            , (SELECT count(*) FROM namespace_enrollment_backfill_item i WHERE i.preview_id = p.id
                AND i.status = 'FAILED') AS failed_items
            """;
    private static final RowMapper<Preview> PREVIEW = (row, index) -> new Preview(row.getObject("id", UUID.class),
            row.getLong("policy_id"), row.getLong("revision"), row.getString("actor_id"),
            Selection.valueOf(row.getString("selection")), instant(row, "enrollment_epoch"),
            instant(row, "created_at"), instant(row, "expires_at"), row.getObject("predecessor_policy_id", Long.class),
            row.getObject("predecessor_policy_revision", Long.class));
    private static final RowMapper<Run> RUN = (row, index) -> new Run(row.getLong("run_id"), PREVIEW.mapRow(row, index),
            RunStatus.valueOf(row.getString("run_status")), row.getString("stop_reason"),
            instant(row, "run_created_at"), instant(row, "run_updated_at"));
    private static final RowMapper<Item> ITEM = (row, index) -> new Item(row.getString("user_id"), row.getLong("namespace_id"),
            row.getString("source_key"), row.getString("organization_member_id"), row.getString("external_identity_id"),
            row.getObject("public_binding_id", Long.class), row.getBoolean("reconsidered"), row.getInt("attempts"));

    private final NamedParameterJdbcTemplate jdbc;

    public NamespaceEnrollmentBackfillRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void savePreview(Preview preview) {
        jdbc.update("""
                INSERT INTO namespace_enrollment_backfill_preview
                    (id, policy_id, revision, actor_id, selection, enrollment_epoch, created_at, expires_at,
                     predecessor_policy_id, predecessor_policy_revision)
                VALUES (:id, :policyId, :revision, :actor, :selection, :epoch, :createdAt, :expiresAt,
                        :predecessorPolicy, :predecessorRevision)
                """, new MapSqlParameterSource("id", preview.id()).addValue("policyId", preview.policyId())
                .addValue("revision", preview.version()).addValue("actor", preview.actor())
                .addValue("selection", preview.selection().name()).addValue("epoch", timestamp(preview.epoch()))
                .addValue("createdAt", timestamp(preview.createdAt())).addValue("expiresAt", timestamp(preview.expiresAt()))
                .addValue("predecessorPolicy", preview.predecessorPolicyId())
                .addValue("predecessorRevision", preview.predecessorPolicyVersion()));
    }

    public Optional<Preview> preview(long policyId, UUID id, String actor, boolean lock) {
        return jdbc.query("""
                SELECT * FROM namespace_enrollment_backfill_preview WHERE policy_id = :policy AND id = :id AND actor_id = :actor
                """ + (lock ? " FOR UPDATE" : ""), Map.of("policy", policyId, "id", id, "actor", actor), PREVIEW).stream().findFirst();
    }

    public void deleteExpiredPreviews(Instant cutoff, int previewLimit, int itemLimit) {
        List<UUID> previews = jdbc.queryForList("""
                SELECT p.id FROM namespace_enrollment_backfill_preview p
                WHERE p.expires_at <= :cutoff
                  AND NOT EXISTS (SELECT 1 FROM namespace_enrollment_backfill_run r WHERE r.preview_id = p.id)
                ORDER BY p.expires_at, p.id LIMIT :limit FOR UPDATE SKIP LOCKED
                """, Map.of("cutoff", timestamp(cutoff), "limit", previewLimit), UUID.class);
        int remaining = itemLimit;
        for (UUID preview : previews) {
            // The claim's snapshot can miss a run committed just before it acquired the preview lock.
            remaining -= jdbc.update("""
                    WITH batch AS (
                        SELECT user_id, namespace_id FROM namespace_enrollment_backfill_item
                        WHERE preview_id = :id AND NOT EXISTS (
                            SELECT 1 FROM namespace_enrollment_backfill_run r WHERE r.preview_id = :id)
                        ORDER BY user_id, namespace_id LIMIT :limit
                    )
                    DELETE FROM namespace_enrollment_backfill_item i USING batch b
                    WHERE i.preview_id = :id AND i.user_id = b.user_id AND i.namespace_id = b.namespace_id
                    """, Map.of("id", preview, "limit", remaining));
            jdbc.update("""
                    DELETE FROM namespace_enrollment_backfill_preview p WHERE p.id = :id
                      AND NOT EXISTS (SELECT 1 FROM namespace_enrollment_backfill_run r WHERE r.preview_id = p.id)
                      AND NOT EXISTS (SELECT 1 FROM namespace_enrollment_backfill_item i WHERE i.preview_id = p.id)
                    """, Map.of("id", preview));
            if (remaining == 0) {
                break;
            }
        }
    }

    public void snapshot(Policy policy, Preview preview, List<String> selectedUsers, List<String> configuredSources) {
        boolean organization = policy.audience() == Audience.ORGANIZATION;
        boolean external = policy.audience() == Audience.EXTERNAL_SOURCES;
        String membership = organization ? """
                JOIN organization_membership m ON m.organization_id = :org AND m.user_id = u.id
                     AND m.status <> 'DEPROVISIONED'
                """ : "";
        String identityFields = organization || external ? """
                b.membership_id, b.membership_lifecycle, b.source_key, b.external_identity_id, b.public_binding_id,
                b.external_identity_lifecycle, b.public_binding_lifecycle
                """ : "NULL, NULL, NULL, NULL, NULL, NULL, NULL";
        String binding = organization || external ? """
                LEFT JOIN LATERAL (
                    SELECT v.* FROM namespace_enrollment_verified_binding v WHERE v.user_id = u.id AND
                """ + (organization ? "v.organization_id = :org AND v.membership_id = m.id" : configuredSources.isEmpty()
                            ? "FALSE" : "v.source_key IN (:configuredSources)") + """
                    ORDER BY v.source_key, v.external_identity_id, v.public_binding_id LIMIT 1
                ) b ON TRUE
                """ : "";
        String reason = """
                CASE WHEN u.system_account THEN 'ACCOUNT_RESERVED'
                     WHEN u.merged_to_user_id IS NOT NULL THEN 'ACCOUNT_MERGED'
                     WHEN u.status <> 'ACTIVE' THEN 'ACCOUNT_INACTIVE'
                     WHEN n.id IS NULL OR n.status <> 'ACTIVE' OR n.type <> 'TEAM' THEN 'NAMESPACE_INELIGIBLE'
                """ + (organization || external ? " WHEN b.source_key IS NULL THEN 'IDENTITY_INELIGIBLE' " : "") + " END";
        var params = new MapSqlParameterSource("id", preview.id()).addValue("policy", policy.id())
                .addValue("org", policy.organizationId()).addValue("selected", selectedUsers)
                .addValue("configuredSources", configuredSources);
        jdbc.update("""
                INSERT INTO namespace_enrollment_backfill_item (preview_id, user_id, username, namespace_id, status, reason,
                    organization_member_id, membership_lifecycle, source_key, external_identity_id, public_binding_id,
                    external_identity_lifecycle, public_binding_lifecycle)
                SELECT :id, u.id, u.display_name, t.namespace_id,
                    CASE WHEN eligibility.reason IS NOT NULL THEN 'SKIPPED'
                         WHEN history.revoked THEN 'REAPPROVAL_REQUIRED' ELSE 'PENDING' END,
                    CASE WHEN eligibility.reason IS NOT NULL THEN eligibility.reason
                         WHEN history.revoked THEN 'PREVIOUSLY_REVOKED' END,
                """ + identityFields + " FROM user_account u " + membership + binding + """
                CROSS JOIN namespace_enrollment_target t
                LEFT JOIN namespace n ON n.id = t.namespace_id
                CROSS JOIN LATERAL (SELECT
                """ + reason + """
                         AS reason) eligibility
                CROSS JOIN LATERAL (SELECT EXISTS (SELECT 1 FROM namespace_enrollment_grant g
                    WHERE g.user_id = u.id AND g.namespace_id = t.namespace_id AND g.terminated_at IS NOT NULL) AS revoked) history
                WHERE t.policy_id = :policy AND t.claimed AND t.removed_at IS NULL
                """ + (preview.selection() == Selection.SELECTED ? " AND u.id IN (:selected)" : ""), params);
    }

    public void snapshotReplacement(Preview preview) {
        jdbc.update("""
                INSERT INTO namespace_enrollment_backfill_item (preview_id, user_id, username, namespace_id, status, reason,
                    organization_member_id, membership_lifecycle, source_key, external_identity_id, external_identity_lifecycle,
                    predecessor_grant_id, predecessor_grant_revision, predecessor_grant_terminated_at)
                SELECT :id, c.user_id, c.username, c.namespace_id,
                    CASE WHEN c.reason IS NULL THEN 'PENDING'
                         WHEN c.reason IN ('PREVIOUSLY_REVOKED', 'REPLACEMENT_EVIDENCE_UNVERIFIED') THEN 'REAPPROVAL_REQUIRED'
                         ELSE 'SKIPPED' END,
                    c.reason, c.organization_member_id, c.membership_lifecycle, c.source_key,
                    c.external_identity_id, c.external_identity_lifecycle,
                    c.predecessor_grant_id, c.grant_revision, c.terminated_at
                 FROM namespace_enrollment_replacement_candidate c
                WHERE c.policy_id = :policy AND c.policy_revision = :revision
                  AND c.predecessor_policy_id = :predecessor AND c.predecessor_policy_revision = :predecessorRevision
                """, Map.of("id", preview.id(), "policy", preview.policyId(), "revision", preview.version(),
                "predecessor", preview.predecessorPolicyId(), "predecessorRevision", preview.predecessorPolicyVersion()));
    }

    public void revalidateReplacement(UUID previewId) {
        jdbc.update("""
                UPDATE namespace_enrollment_backfill_item i
                   SET status = CASE WHEN proof.reason IN ('PREVIOUSLY_REVOKED', 'REPLACEMENT_EVIDENCE_UNVERIFIED')
                                     THEN 'REAPPROVAL_REQUIRED' ELSE 'SKIPPED' END,
                       reason = proof.reason, updated_at = clock_timestamp()
                  FROM namespace_enrollment_replacement_item_check proof
                 WHERE proof.preview_id = :id AND i.preview_id = proof.preview_id
                   AND i.user_id = proof.user_id AND i.namespace_id = proof.namespace_id
                   AND i.status = 'PENDING' AND proof.reason IS NOT NULL
                """, Map.of("id", previewId));
    }

    public List<String> eligibleUsers(UUID previewId, long target, String after, int size) {
        return jdbc.queryForList("""
                SELECT user_id FROM namespace_enrollment_backfill_item WHERE preview_id = :id AND namespace_id = :target
                   AND status IN ('PENDING', 'REAPPROVAL_REQUIRED')
                """ + (after == null ? "" : " AND user_id > :after") + " ORDER BY user_id LIMIT :size",
                new MapSqlParameterSource("id", previewId).addValue("target", target).addValue("after", after).addValue("size", size),
                String.class);
    }

    public void markExisting(UUID previewId, long target, Collection<String> userIds) {
        if (!userIds.isEmpty()) {
            jdbc.update("""
                    UPDATE namespace_enrollment_backfill_item SET status = 'EXISTING_ACCESS', reason = NULL
                     WHERE preview_id = :id AND namespace_id = :target AND user_id IN (:users)
                    """, Map.of("id", previewId, "target", target, "users", userIds));
        }
    }

    public Page<NamespaceEnrollmentBackfillItemResponse> items(UUID previewId, String stopReason, int page, int size) {
        long total = jdbc.queryForObject("""
                SELECT count(*) FROM namespace_enrollment_backfill_item WHERE preview_id = :id
                """, Map.of("id", previewId), Long.class);
        return new Page<>(itemRows(previewId, stopReason, page, size), total);
    }

    public PreviewItems previewItems(UUID previewId, int page, int size) {
        var counts = new EnumMap<ItemStatus, Long>(ItemStatus.class);
        jdbc.query("""
                SELECT status, count(*) AS item_count
                FROM namespace_enrollment_backfill_item WHERE preview_id = :id GROUP BY status
                """, Map.of("id", previewId), row -> {
            counts.put(ItemStatus.valueOf(row.getString("status")), row.getLong("item_count"));
        });
        return new PreviewItems(itemRows(previewId, null, page, size), counts);
    }

    private List<NamespaceEnrollmentBackfillItemResponse> itemRows(UUID previewId, String stopReason, int page, int size) {
        var params = page(page, size).addValue("id", previewId).addValue("stopReason", stopReason);
        return jdbc.query("""
                SELECT user_id, username, namespace_id,
                   CASE WHEN cast(:stopReason AS text) IS NOT NULL AND status = 'PENDING' THEN 'SKIPPED' ELSE status END AS status,
                   CASE WHEN cast(:stopReason AS text) IS NOT NULL AND status = 'PENDING' THEN :stopReason ELSE reason END AS reason
                FROM namespace_enrollment_backfill_item WHERE preview_id = :id
                ORDER BY user_id, namespace_id LIMIT :size OFFSET :offset
                """, params, (row, index) -> new NamespaceEnrollmentBackfillItemResponse(row.getString("user_id"),
                        row.getString("username"), row.getLong("namespace_id"), ItemStatus.valueOf(row.getString("status")), row.getString("reason")));
    }

    public List<Long> targets(UUID previewId) {
        return jdbc.queryForList("""
                SELECT DISTINCT namespace_id FROM namespace_enrollment_backfill_item WHERE preview_id = :id ORDER BY namespace_id
                """, Map.of("id", previewId), Long.class);
    }

    public int approveAgain(UUID id, List<String> users) {
        if (users.isEmpty()) {
            return 0;
        }
        return jdbc.queryForObject("""
                WITH approved AS (
                  UPDATE namespace_enrollment_backfill_item SET status = 'PENDING', reason = NULL, reconsidered = TRUE,
                      updated_at = clock_timestamp()
                  WHERE preview_id = :id AND user_id IN (:users) AND status = 'REAPPROVAL_REQUIRED' RETURNING user_id
                ) SELECT count(DISTINCT user_id) FROM approved
                """, Map.of("id", id, "users", users), Integer.class);
    }

    public Run createRun(Preview preview) {
        long id = jdbc.queryForObject("""
                INSERT INTO namespace_enrollment_backfill_run (preview_id) VALUES (:id) RETURNING id
                """, Map.of("id", preview.id()), Long.class);
        return run(preview.policyId(), id, false).orElseThrow();
    }

    public Optional<Run> runByPreview(UUID previewId) {
        return jdbc.query(RUN_COLUMNS + RUN_FROM + " WHERE p.id = :id", Map.of("id", previewId), RUN).stream().findFirst();
    }

    public Optional<Run> run(long policyId, long runId, boolean lock) {
        return jdbc.query(RUN_COLUMNS + RUN_FROM + " WHERE p.policy_id = :policy AND r.id = :run"
                + (lock ? " FOR UPDATE OF r" : ""), Map.of("policy", policyId, "run", runId), RUN).stream().findFirst();
    }

    public Page<RunSummary> runs(long policyId, String actor, boolean deployment, int page, int size) {
        var params = page(page, size).addValue("policy", policyId).addValue("actor", actor);
        String where = " WHERE p.policy_id = :policy " + (deployment ? "" : """
                AND NOT EXISTS (SELECT 1 FROM namespace_enrollment_backfill_item i
                    WHERE i.preview_id = p.id AND NOT EXISTS (SELECT 1 FROM namespace_member m
                        WHERE m.namespace_id = i.namespace_id AND m.user_id = :actor AND m.role = 'OWNER'))
                """);
        long count = jdbc.queryForObject("SELECT count(*)" + RUN_FROM + where, params, Long.class);
        List<RunSummary> rows = jdbc.query(RUN_COLUMNS + RUN_COUNTS + RUN_FROM + where + " ORDER BY r.id DESC LIMIT :size OFFSET :offset", params,
                (row, index) -> new RunSummary(RUN.mapRow(row, index), row.getLong("failed_items")));
        return new Page<>(rows, count);
    }

    public long countFailures(UUID previewId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM namespace_enrollment_backfill_item WHERE preview_id = :id AND status = 'FAILED'
                """, Map.of("id", previewId), Long.class);
    }

    public List<QueuedRun> queuedRuns(int limit) {
        return jdbc.query("""
                SELECT r.id, p.id AS preview_id, p.policy_id, policy.organization_id
                """ + RUN_FROM + """
                JOIN namespace_enrollment_policy policy ON policy.id = p.policy_id
                WHERE r.status IN ('PENDING', 'RUNNING') ORDER BY r.updated_at, r.id LIMIT :limit
                """, Map.of("limit", limit), (row, index) -> new QueuedRun(row.getLong("id"),
                row.getObject("preview_id", UUID.class), row.getLong("policy_id"), row.getString("organization_id")));
    }

    public Optional<Item> nextItem(UUID previewId) {
        return jdbc.query("""
                SELECT * FROM namespace_enrollment_backfill_item WHERE preview_id = :id AND status = 'PENDING'
                 ORDER BY user_id, namespace_id LIMIT 1
                """, Map.of("id", previewId), ITEM).stream().findFirst();
    }

    public void boundWorkTransaction() {
        jdbc.getJdbcTemplate().execute("SET LOCAL lock_timeout TO '750ms'");
        jdbc.getJdbcTemplate().execute("SET LOCAL statement_timeout TO '2s'");
    }

    public void markRun(long runId, RunStatus state, String reason) {
        jdbc.update("""
                UPDATE namespace_enrollment_backfill_run SET status = :state, stop_reason = :reason,
                    updated_at = clock_timestamp() WHERE id = :id
                """, new MapSqlParameterSource("id", runId).addValue("state", state.name()).addValue("reason", reason));
    }

    public boolean completeItem(UUID previewId, Item item, ItemStatus status, String reason) {
        return jdbc.update("""
                UPDATE namespace_enrollment_backfill_item SET status = :status, reason = :reason,
                    attempts = attempts + 1, updated_at = clock_timestamp()
                WHERE preview_id = :id AND user_id = :user AND namespace_id = :namespace
                    AND status = 'PENDING' AND attempts = :attempts
                """, new MapSqlParameterSource("id", previewId).addValue("user", item.userId())
                .addValue("namespace", item.namespaceId()).addValue("status", status.name()).addValue("reason", reason)
                .addValue("attempts", item.attempts())) == 1;
    }

    public int retryFailures(UUID previewId) {
        return jdbc.update("""
                UPDATE namespace_enrollment_backfill_item SET status = 'PENDING', reason = NULL, updated_at = clock_timestamp()
                  WHERE preview_id = :id AND status = 'FAILED'
                """, Map.of("id", previewId));
    }

    public record Preview(UUID id, long policyId, long version, String actor, Selection selection,
                          Instant epoch, Instant createdAt, Instant expiresAt, Long predecessorPolicyId,
                          Long predecessorPolicyVersion) {}
    public record PreviewItems(List<NamespaceEnrollmentBackfillItemResponse> items, Map<ItemStatus, Long> statusCounts) {
        public long total() {
            return statusCounts.values().stream().mapToLong(Long::longValue).sum();
        }
    }
    public record Run(long id, Preview preview, RunStatus status, String stopReason, Instant createdAt, Instant updatedAt) {}
    public record RunSummary(Run run, long failedItems) {}
    public record QueuedRun(long id, UUID previewId, long policyId, String organizationId) {}
    public record Item(String userId, long namespaceId, String sourceKey, String organizationMemberId,
                       String externalIdentityId, Long publicBindingId, boolean reconsidered, int attempts) {}
}
