package com.iflytek.skillhub.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Serializes one source grant with the existing Namespace writers and records its audit in the same transaction. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class NamespaceEnrollmentGrantService {
    public enum Origin { AUTOMATIC, BACKFILL }

    public enum Result { GRANTED, ALREADY_HAS_ACCESS, RECONFIRMATION_REQUIRED, REPLACEMENT_EVIDENCE_UNVERIFIED, INELIGIBLE, STALE_POLICY }

    public record GrantRequest(long policyId, long revision, long namespaceId, String userId,
                               String organizationMemberId, String externalIdentityId, Long publicBindingId,
                               String sourceKey, Origin origin, String actorUserId, Long runId, Long factId,
                               boolean explicitlyReconfirmed, Instant confirmedAt) {}

    private record Policy(String scope, String organizationId, String status, Instant enabledAt) {}

    private record Evidence(String sourceKey, String memberId, String externalId, Long publicId,
                            Long membershipLifecycle, Long externalLifecycle, Long publicLifecycle) {}

    private record Replacement(long policyId, long revision, Long grantId) {}

    private record Snapshot(Instant observedAt, boolean reconfirmed, Evidence evidence, Replacement replacement) {}

    private static final RowMapper<Snapshot> SNAPSHOT = (row, index) -> {
        Long predecessorId = row.getObject("predecessor_policy_id", Long.class);
        var replacement = predecessorId == null ? null : new Replacement(predecessorId,
                row.getLong("predecessor_policy_revision"), row.getObject("predecessor_grant_id", Long.class));
        return new Snapshot(timestamp(row, "observed_at"), row.getBoolean("reconfirmed"),
                new Evidence(row.getString("source_key"), row.getString("organization_member_id"),
                        row.getString("external_identity_id"), row.getObject("public_binding_id", Long.class),
                        row.getObject("membership_lifecycle", Long.class), row.getObject("external_identity_lifecycle", Long.class),
                        row.getObject("public_binding_lifecycle", Long.class)), replacement);
    };

    private final NamedParameterJdbcTemplate jdbc;
    private final NamespaceEnrollmentGate gate;
    private final NamespaceAccessService namespaceAccess;
    private final AuditLogService audit;
    private final ObjectMapper json;

    public NamespaceEnrollmentGrantService(NamedParameterJdbcTemplate jdbc, NamespaceEnrollmentGate gate,
                                          NamespaceAccessService namespaceAccess, AuditLogService audit,
                                          ObjectMapper json) {
        this.jdbc = jdbc;
        this.gate = gate;
        this.namespaceAccess = namespaceAccess;
        this.audit = audit;
        this.json = json;
    }

    /** Caller owns a READ COMMITTED item transaction and any management authorization. */
    public Result apply(GrantRequest request) {
        Optional<Instant> epoch = gate.lockEnabledSince();
        if (epoch.isEmpty()) {
            return Result.STALE_POLICY;
        }
        var parameters = parameters(request);
        Policy policy = jdbc.query("""
                SELECT scope, organization_id, status, enabled_at
                  FROM namespace_enrollment_policy
                 WHERE id = :policy AND revision = :revision FOR NO KEY UPDATE
                """, parameters, (row, index) -> new Policy(row.getString("scope"),
                row.getString("organization_id"), row.getString("status"), timestamp(row, "enabled_at")))
                .stream().findFirst().orElse(null);
        if (policy == null || !"ENABLED".equals(policy.status()) || policy.enabledAt() == null) {
            return Result.STALE_POLICY;
        }
        Snapshot snapshot = snapshot(request, policy, epoch.get(), parameters);
        if (snapshot == null || snapshot.observedAt().isBefore(policy.enabledAt())
                || snapshot.observedAt().isBefore(epoch.get())) {
            return Result.STALE_POLICY;
        }
        if (!"ALL_ACCOUNTS".equals(policy.scope()) && !matchesProof(request, snapshot.evidence())) {
            return Result.INELIGIBLE;
        }
        if (!exists("""
                SELECT n.id FROM namespace n
                  JOIN namespace_enrollment_target t ON t.namespace_id = n.id AND t.policy_id = :policy
                 WHERE n.id = :namespace AND n.type = 'TEAM' AND n.status = 'ACTIVE'
                   AND t.claimed AND t.removed_at IS NULL
                 FOR UPDATE OF n
                """, parameters)) {
            return Result.STALE_POLICY;
        }
        // Other workflows lock accounts and identity roots before the Namespace. Use NOWAIT on
        // those rows here so an enrollment attempt cannot invert their lock order and hold them up.
        if (!exists("""
                SELECT id FROM user_account WHERE id = :user AND status = 'ACTIVE' AND NOT system_account
                   AND merged_to_user_id IS NULL FOR SHARE NOWAIT
                """, parameters)) {
            return Result.INELIGIBLE;
        }
        var replacement = snapshot.replacement();
        boolean verified = verifyEvidence(policy, snapshot.evidence(), parameters);
        if (verified && namespaceAccess.findRole(request.namespaceId(), request.userId()).isPresent()) {
            return Result.ALREADY_HAS_ACCESS;
        }
        if (replacement != null) {
            String reason = replacementExclusion(parameters);
            if (reason != null) {
                return switch (reason) {
                    case "PREVIOUSLY_REVOKED" -> Result.RECONFIRMATION_REQUIRED;
                    case "REPLACEMENT_EVIDENCE_UNVERIFIED" -> Result.REPLACEMENT_EVIDENCE_UNVERIFIED;
                    default -> Result.INELIGIBLE;
                };
            }
            if (!verified) {
                return Result.REPLACEMENT_EVIDENCE_UNVERIFIED;
            }
        } else {
            if (!verified) {
                return Result.INELIGIBLE;
            }
            Instant lastTermination = jdbc.query("""
                    SELECT terminated_at FROM namespace_enrollment_grant
                     WHERE namespace_id = :namespace AND user_id = :user AND terminated_at IS NOT NULL
                     ORDER BY terminated_at DESC LIMIT 1
                    """, parameters, (row, index) -> timestamp(row, "terminated_at")).stream().findFirst().orElse(null);
            if (lastTermination != null && (!snapshot.reconfirmed() || !snapshot.observedAt().isAfter(lastTermination))) {
                return Result.RECONFIRMATION_REQUIRED;
            }
        }
        // An existing suspended grant is retained with its original proof. Reconfirmation is
        // required only for a terminated cycle, and cannot add a second live cycle.
        if (exists("""
                SELECT id FROM namespace_enrollment_grant
                 WHERE namespace_id = :namespace AND user_id = :user AND terminated_at IS NULL
                """, parameters)) {
            return Result.INELIGIBLE;
        }
        parameters.addValue("predecessorGrant", replacement == null ? null : replacement.grantId());
        Long grantId = jdbc.queryForObject("""
                INSERT INTO namespace_enrollment_grant
                    (policy_id, revision, namespace_id, user_id, organization_id, organization_member_id,
                     external_identity_id, public_binding_id, membership_lifecycle, external_identity_lifecycle,
                     public_binding_lifecycle, source_key, origin, actor_user_id, run_id, fact_id, predecessor_grant_id)
                VALUES (:policy, :revision, :namespace, :user, :organization, :member,
                        :external, :public, :memberLifecycle, :externalLifecycle, :publicLifecycle,
                        :source, :origin, :actor, :run, :fact, :predecessorGrant)
                RETURNING id
                """, parameters, Long.class);
        ObjectNode detail = auditDetail(request.policyId(), request.revision(), request.namespaceId(), request.userId(),
                (String) parameters.getValue("source")).put("origin", request.origin().name());
        if (request.runId() != null) {
            detail.put("runId", request.runId());
        }
        if (request.factId() != null) {
            detail.put("factId", request.factId());
        }
        if (replacement != null) {
            detail.put("predecessorPolicyId", replacement.policyId()).put("predecessorPolicyVersion", replacement.revision())
                    .put("predecessorGrantId", replacement.grantId());
        }
        audit.recordNamespaceEnrollment(request.actorUserId(), "NAMESPACE_ENROLLMENT_GRANTED", grantId,
                policy.organizationId(), request.userId(), detail.toString());
        return Result.GRANTED;
    }

    /** Caller holds its authorized policy and Namespace locks through commit. */
    public boolean revoke(long policyId, long namespaceId, String userId, long grantId, String actorUserId) {
        var parameters = new MapSqlParameterSource("policy", policyId).addValue("namespace", namespaceId)
                .addValue("user", userId).addValue("grant", grantId);
        return terminate(parameters, " AND id = :grant AND namespace_id = :namespace AND user_id = :user",
                actorUserId, "ADMIN_REVOKED") == 1;
    }

    /** Caller holds its authorized policy and affected Namespace locks through commit. */
    public int terminatePolicyGrants(long policyId, Collection<Long> namespaceIds, Collection<String> sourceKeys,
                                     boolean all, String actorUserId, String reason) {
        var parameters = new MapSqlParameterSource("policy", policyId);
        if (all) {
            return terminate(parameters, "", actorUserId, reason);
        }
        if (namespaceIds.isEmpty() && sourceKeys.isEmpty()) {
            return 0;
        }
        var match = new ArrayList<String>(2);
        if (!namespaceIds.isEmpty()) {
            match.add("namespace_id IN (:namespaces)");
            parameters.addValue("namespaces", namespaceIds);
        }
        if (!sourceKeys.isEmpty()) {
            match.add("source_key IN (:sources)");
            parameters.addValue("sources", sourceKeys);
        }
        return terminate(parameters, " AND (" + String.join(" OR ", match) + ")", actorUserId, reason);
    }

    private int terminate(MapSqlParameterSource parameters, String filter, String actorUserId, String reason) {
        parameters.addValue("reason", reason);
        List<TerminatedGrant> grants = jdbc.query("""
                WITH locked AS MATERIALIZED (
                    SELECT id FROM namespace_enrollment_grant WHERE policy_id = :policy AND terminated_at IS NULL
                """ + filter + """
                     ORDER BY id FOR UPDATE
                ), changed AS (
                    UPDATE namespace_enrollment_grant g SET terminated_at = clock_timestamp(), termination_reason = :reason
                      FROM locked WHERE g.id = locked.id
                     RETURNING g.id, g.policy_id, g.revision, g.namespace_id, g.user_id, g.source_key
                )
                SELECT g.*, p.organization_id FROM changed g JOIN namespace_enrollment_policy p ON p.id = g.policy_id
                """, parameters, (row, index) -> new TerminatedGrant(row.getLong("id"), row.getLong("policy_id"),
                row.getLong("revision"), row.getLong("namespace_id"), row.getString("user_id"),
                row.getString("source_key"), row.getString("organization_id")));
        for (TerminatedGrant grant : grants) {
            String details = auditDetail(grant.policyId(), grant.revision(), grant.namespaceId(), grant.userId(),
                    grant.sourceKey()).put("reason", reason).toString();
            audit.recordNamespaceEnrollment(actorUserId, "NAMESPACE_ENROLLMENT_REVOKED", grant.id(),
                    grant.organizationId(), grant.userId(), details);
        }
        return grants.size();
    }

    private record TerminatedGrant(long id, long policyId, long revision, long namespaceId, String userId,
                                   String sourceKey, String organizationId) {}

    private Snapshot snapshot(GrantRequest request, Policy policy, Instant epoch, MapSqlParameterSource parameters) {
        if (request.origin() == Origin.AUTOMATIC) {
            parameters.addValue("kind", "ORGANIZATION".equals(policy.scope()) ? "ORGANIZATION_BINDING" : "ACTIVATION")
                    .addValue("policyOrganization", policy.organizationId());
            return jdbc.query("""
                    SELECT f.*, f.occurred_at AS observed_at, FALSE AS reconfirmed,
                           NULL::bigint AS predecessor_policy_id, NULL::bigint AS predecessor_policy_revision,
                           NULL::bigint AS predecessor_grant_id
                      FROM namespace_enrollment_fact f JOIN namespace_enrollment_work w ON w.fact_id = f.id
                     WHERE f.id = :fact AND f.user_id = :user AND f.automatic_eligible AND f.kind = :kind
                       AND f.organization_id IS NOT DISTINCT FROM :policyOrganization
                       AND w.policy_id = :policy AND w.revision = :revision AND w.namespace_id = :namespace
                    """, parameters, SNAPSHOT).stream().findFirst().orElse(null);
        }
        parameters.addValue("epoch", epoch.atOffset(java.time.ZoneOffset.UTC));
        return jdbc.query("""
                SELECT i.*, p.created_at AS observed_at, i.reconsidered AS reconfirmed,
                       p.predecessor_policy_id, p.predecessor_policy_revision
                  FROM namespace_enrollment_backfill_run r JOIN namespace_enrollment_backfill_preview p ON p.id = r.preview_id
                  JOIN namespace_enrollment_backfill_item i ON i.preview_id = p.id
                 WHERE r.id = :run AND p.policy_id = :policy AND p.revision = :revision AND p.actor_id = :actor
                   AND p.enrollment_epoch = :epoch AND i.namespace_id = :namespace AND i.user_id = :user
                   AND (p.selection <> 'REPLACEMENT' OR (r.status IN ('PENDING', 'RUNNING') AND i.status = 'PENDING'))
                """, parameters, SNAPSHOT).stream().findFirst()
                .filter(snapshot -> request.confirmedAt() == null || request.confirmedAt().equals(snapshot.observedAt()))
                .map(snapshot -> new Snapshot(snapshot.observedAt(), snapshot.reconfirmed() && request.explicitlyReconfirmed(),
                        snapshot.evidence(), snapshot.replacement()))
                .orElse(null);
    }

    private String replacementExclusion(MapSqlParameterSource parameters) {
        return jdbc.query("""
                SELECT proof.reason FROM namespace_enrollment_replacement_item_check proof
                  JOIN namespace_enrollment_backfill_run r ON r.preview_id = proof.preview_id
                 WHERE r.id = :run AND proof.user_id = :user AND proof.namespace_id = :namespace
                """, parameters, (ResultSetExtractor<String>) row -> row.next() ? row.getString("reason")
                : "REPLACEMENT_EVIDENCE_UNVERIFIED");
    }

    private boolean verifyEvidence(Policy policy, Evidence evidence, MapSqlParameterSource parameters) {
        if ("ALL_ACCOUNTS".equals(policy.scope())) {
            parameters.addValue("organization", null).addValue("member", null).addValue("external", null)
                    .addValue("public", null).addValue("memberLifecycle", null).addValue("externalLifecycle", null)
                    .addValue("publicLifecycle", null).addValue("source", null);
            return true;
        }
        parameters.addValue("member", evidence.memberId()).addValue("external", evidence.externalId())
                .addValue("public", evidence.publicId()).addValue("memberLifecycle", evidence.membershipLifecycle())
                .addValue("externalLifecycle", evidence.externalLifecycle()).addValue("publicLifecycle", evidence.publicLifecycle())
                .addValue("source", evidence.sourceKey());
        if (evidence.sourceKey() == null || (evidence.externalId() == null) == (evidence.publicId() == null)) {
            return false;
        }
        if ("EXTERNAL_SOURCES".equals(policy.scope()) && !exists("""
                SELECT policy_id FROM namespace_enrollment_source WHERE policy_id = :policy AND source_key = :source
                """, parameters)) {
            return false;
        }
        if (evidence.externalId() != null) {
            if (!exists("""
                    SELECT e.id FROM external_identity e JOIN login_connection c ON c.id = e.connection_id
                     WHERE e.id = :external AND e.user_id = :user FOR SHARE OF e, c NOWAIT
                    """, parameters)) {
                return false;
            }
        } else if (!exists("""
                SELECT id FROM identity_binding WHERE id = :public AND user_id = :user FOR SHARE NOWAIT
                """, parameters)) {
            return false;
        }
        var binding = jdbc.query("""
                SELECT b.organization_id FROM namespace_enrollment_verified_binding b
                 WHERE b.user_id = :user AND b.source_key = :source
                   AND b.external_identity_id IS NOT DISTINCT FROM :external
                   AND b.public_binding_id IS NOT DISTINCT FROM :public
                   AND b.external_identity_lifecycle IS NOT DISTINCT FROM :externalLifecycle
                   AND b.public_binding_lifecycle IS NOT DISTINCT FROM :publicLifecycle
                   AND b.membership_id IS NOT DISTINCT FROM :member
                   AND b.membership_lifecycle IS NOT DISTINCT FROM :memberLifecycle
                """, parameters, (row, index) -> new Binding(row.getString("organization_id")))
                .stream().findFirst().orElse(null);
        if (binding == null) {
            return false;
        }
        parameters.addValue("organization", binding.organizationId());
        if (binding.organizationId() != null && !exists("""
                SELECT id FROM organization WHERE id = :organization AND status = 'ACTIVE' FOR SHARE NOWAIT
                """, parameters)) {
            return false;
        }
        if ("ORGANIZATION".equals(policy.scope())
                && !Objects.equals(binding.organizationId(), policy.organizationId())) {
            return false;
        }
        return evidence.memberId() == null || exists("""
                SELECT id FROM organization_membership
                 WHERE id = :member AND organization_id = :organization AND user_id = :user AND status = 'ACTIVE'
                   AND namespace_enrollment_lifecycle = :memberLifecycle FOR SHARE NOWAIT
                """, parameters);
    }

    private record Binding(String organizationId) {}

    private static boolean matchesProof(GrantRequest request, Evidence evidence) {
        return Objects.equals(request.organizationMemberId(), evidence.memberId())
                && Objects.equals(request.externalIdentityId(), evidence.externalId())
                && Objects.equals(request.publicBindingId(), evidence.publicId())
                && Objects.equals(request.sourceKey(), evidence.sourceKey());
    }

    private boolean exists(String sql, MapSqlParameterSource parameters) {
        ResultSetExtractor<Boolean> present = ResultSet::next;
        return Boolean.TRUE.equals(jdbc.query(sql, parameters, present));
    }

    private static MapSqlParameterSource parameters(GrantRequest request) {
        return new MapSqlParameterSource("policy", request.policyId()).addValue("revision", request.revision())
                .addValue("namespace", request.namespaceId()).addValue("user", request.userId())
                .addValue("fact", request.factId()).addValue("run", request.runId()).addValue("actor", request.actorUserId())
                .addValue("origin", request.origin().name());
    }

    private ObjectNode auditDetail(long policyId, long revision, long namespaceId, String userId, String sourceKey) {
        return json.createObjectNode().put("policyId", policyId).put("revision", revision)
                .put("namespaceId", namespaceId).put("userId", userId).put("sourceKey", sourceKey);
    }

    private static Instant timestamp(ResultSet result, String column) throws SQLException {
        OffsetDateTime value = result.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
