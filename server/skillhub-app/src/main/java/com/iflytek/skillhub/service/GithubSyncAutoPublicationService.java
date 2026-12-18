package com.iflytek.skillhub.service;

import com.iflytek.skillhub.domain.audit.AuditDetail;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.githubsync.GithubSyncAutoPublicationPolicy;
import com.iflytek.skillhub.domain.githubsync.GithubSyncScanCompletionHook;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.namespace.NamespaceType;
import com.iflytek.skillhub.domain.review.ReviewAutoPublicationHandoff;
import com.iflytek.skillhub.domain.review.ReviewDecisionMethod;
import com.iflytek.skillhub.domain.review.ReviewOriginType;
import com.iflytek.skillhub.domain.review.ReviewService;
import com.iflytek.skillhub.domain.review.ReviewSubjectType;
import com.iflytek.skillhub.domain.review.ReviewTask;
import com.iflytek.skillhub.domain.review.ReviewTaskRepository;
import com.iflytek.skillhub.domain.review.ReviewTaskStatus;
import com.iflytek.skillhub.domain.security.ScannerType;
import com.iflytek.skillhub.domain.security.SecurityAudit;
import com.iflytek.skillhub.domain.security.SecurityAuditRepository;
import com.iflytek.skillhub.domain.security.SecurityVerdict;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillStatus;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVersionRepository;
import com.iflytek.skillhub.domain.skill.SkillVersionStatus;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.githubsync.GithubSourceBinding;
import com.iflytek.skillhub.githubsync.GithubSourceRepository;
import com.iflytek.skillhub.githubsync.GithubSourceStatus;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Decides system approval of a trusted GitHub-sync content update after its scan round completes.
 *
 * <p>This is the GitHub-sync counterpart of team-only automatic publication: a {@code SUPER_ADMIN}
 * grant on a {@code github_source_binding} is snapshotted onto the {@link ReviewTask} at submission,
 * and a {@code SAFE} current scan round approves the update automatically. Every failed precondition
 * hands the task to normal review, so the scan transaction always commits. The
 * {@link com.iflytek.skillhub.listener.GithubSyncReviewResolutionListener} still runs the
 * {@code FOR UPDATE OF binding} + {@code latest_ingestion_id} fence at commit.
 */
@Service
public class GithubSyncAutoPublicationService implements GithubSyncAutoPublicationPolicy,
        GithubSyncScanCompletionHook {

    private static final Logger log = LoggerFactory.getLogger(GithubSyncAutoPublicationService.class);

    private final ReviewTaskRepository reviewTaskRepository;
    private final NamespaceRepository namespaceRepository;
    private final SkillRepository skillRepository;
    private final SkillVersionRepository skillVersionRepository;
    private final SecurityAuditRepository securityAuditRepository;
    private final GithubSourceRepository githubSourceRepository;
    private final ReviewAutoPublicationHandoff handoff;
    private final ReviewService reviewService;
    private final AuditLogService auditLogService;
    private final EntityManager entityManager;
    private final JdbcTemplate jdbc;

    public GithubSyncAutoPublicationService(ReviewTaskRepository reviewTaskRepository,
                                            NamespaceRepository namespaceRepository,
                                            SkillRepository skillRepository,
                                            SkillVersionRepository skillVersionRepository,
                                            SecurityAuditRepository securityAuditRepository,
                                            GithubSourceRepository githubSourceRepository,
                                            ReviewAutoPublicationHandoff handoff,
                                            ReviewService reviewService,
                                            AuditLogService auditLogService,
                                            EntityManager entityManager,
                                            JdbcTemplate jdbc) {
        this.reviewTaskRepository = reviewTaskRepository;
        this.namespaceRepository = namespaceRepository;
        this.skillRepository = skillRepository;
        this.skillVersionRepository = skillVersionRepository;
        this.securityAuditRepository = securityAuditRepository;
        this.githubSourceRepository = githubSourceRepository;
        this.handoff = handoff;
        this.reviewService = reviewService;
        this.auditLogService = auditLogService;
        this.entityManager = entityManager;
        this.jdbc = jdbc;
    }

    @Override
    public UUID grantForSubmission(Long sourceId, Skill skill, boolean newSkill,
                                   SkillVisibility targetVisibility) {
        if (sourceId == null || !isEligibleUpdate(skill, newSkill, targetVisibility)) {
            return null;
        }
        return githubSourceRepository.findById(sourceId)
                .filter(binding -> binding.getStatus() == GithubSourceStatus.ACTIVE)
                .filter(binding -> namespaceRepository.findById(binding.getNamespaceId())
                        .filter(namespace -> namespace.getType() == NamespaceType.CATALOG
                                && namespace.getStatus() == NamespaceStatus.ACTIVE)
                        .isPresent())
                .filter(GithubSourceBinding::isAutoPublicationTrusted)
                .map(GithubSourceBinding::getAutoPublishTrustGrantId)
                .orElse(null);
    }

    @Override
    public void lockForScanCompletion(Long versionId, SecurityAudit audit) {
        Optional<ReviewTask> candidate = eligiblePendingTask(versionId);
        if (candidate.isEmpty()) {
            return;
        }
        ReviewTask task = candidate.get();
        // Lock the source binding first: revocation (handOffSource) holds the binding lock before
        // touching review_task, whose FK updates take row locks on skill_version/namespace. Locking
        // those first would invert the order and deadlock against a concurrent revocation.
        // Deliberately do NOT lock namespace: this service only serves the immutable @github CATALOG
        // namespace (NamespaceAccessPolicy.isImmutable forbids freeze/archive/delete/member grants),
        // so the serialization point is github_source_binding, not namespace. Locking namespace would
        // invert against recordDiscoveryBatch(CURATED_REPOSITORY) (namespace FOR UPDATE -> binding
        // upsert) and against BatchReviewAppService.decide (skill -> skill_version -> namespace).
        resolveSourceId(task.getGithubSyncIngestionId())
                .flatMap(githubSourceRepository::findLockedById)
                .ifPresent(entityManager::refresh);
        skillRepository.findLockedById(task.getSkillId()).ifPresent(entityManager::refresh);
        skillVersionRepository.findByIdForUpdate(versionId).ifPresent(entityManager::refresh);
        // A competing callback may have settled this round while this transaction waited.
        entityManager.refresh(audit);
        entityManager.detach(task);
    }

    @Override
    public void onCurrentScanCompleted(Long versionId, String scanTaskId, SecurityVerdict verdict) {
        entityManager.flush();
        Optional<ReviewTask> candidate = eligiblePendingTask(versionId);
        if (candidate.isEmpty()) {
            return;
        }
        ReviewTask task = candidate.get();
        Optional<String> rejection = verdict == SecurityVerdict.SAFE
                ? approvalRejection(task, versionId, scanTaskId)
                : Optional.of("SCAN_NOT_SAFE");
        if (rejection.isPresent()) {
            fallBack(task, rejection.get(), scanTaskId);
            return;
        }
        SkillVersion version = skillVersionRepository.findById(versionId).orElseThrow();
        Skill skill = skillRepository.findById(task.getSkillId()).orElseThrow();
        UUID grantId = task.getAutoPublicationGrantId();
        Long sourceId = resolveSourceId(task.getGithubSyncIngestionId()).orElse(null);
        if (!reviewService.approveAutomatically(task, skill, version, scanTaskId)) {
            return;
        }
        auditLogService.record(null, "GITHUB_SYNC_AUTO_PUBLICATION_APPROVE", "REVIEW_TASK", task.getId(),
                null, null, null, AuditDetail.builder()
                        .put("namespaceId", task.getNamespaceId())
                        .put("sourceId", sourceId)
                        .put("ingestionId", task.getGithubSyncIngestionId().toString())
                        .put("skillVersionId", versionId)
                        .put("scanTaskId", scanTaskId)
                        .put("grantId", grantId.toString())
                        .put("decisionMethod", ReviewDecisionMethod.SYSTEM_AUTOMATIC.name())
                        .build());
        log.info("GitHub-sync automatic publication approved [reviewTaskId={}, versionId={}, scanTaskId={}]",
                task.getId(), versionId, scanTaskId);
    }

    @Override
    public void onCurrentScanFailed(Long versionId, String scanTaskId) {
        entityManager.flush();
        eligiblePendingTask(versionId).ifPresent(task -> fallBack(task, "SCAN_FAILED", scanTaskId));
    }

    private Optional<ReviewTask> eligiblePendingTask(Long versionId) {
        return reviewTaskRepository.findBySkillVersionIdAndStatus(versionId, ReviewTaskStatus.PENDING)
                .filter(task -> task.getAutoPublicationGrantId() != null)
                .filter(task -> task.getOriginType() == ReviewOriginType.GITHUB_SYNC)
                .filter(task -> task.getGithubSyncIngestionId() != null);
    }

    private Optional<String> approvalRejection(ReviewTask task, Long versionId, String scanTaskId) {
        if (!task.hasActiveAutoPublicationEligibility()) {
            return Optional.of("ELIGIBILITY_CANCELLED");
        }
        if (task.getSubjectType() != ReviewSubjectType.SKILL_VERSION
                || task.getOriginType() != ReviewOriginType.GITHUB_SYNC
                || task.getGithubSyncIngestionId() == null) {
            return Optional.of("OUT_OF_SCOPE");
        }
        Namespace namespace = namespaceRepository.findById(task.getNamespaceId()).orElse(null);
        if (namespace == null
                || namespace.getType() != NamespaceType.CATALOG
                || namespace.getStatus() != NamespaceStatus.ACTIVE) {
            return Optional.of("NAMESPACE_NOT_ELIGIBLE");
        }
        Long sourceId = resolveSourceId(task.getGithubSyncIngestionId()).orElse(null);
        GithubSourceBinding binding = sourceId == null ? null
                : githubSourceRepository.findById(sourceId).orElse(null);
        if (binding == null
                || binding.getStatus() != GithubSourceStatus.ACTIVE
                || !binding.isAutoPublicationTrusted()
                || !Objects.equals(binding.getAutoPublishTrustGrantId(), task.getAutoPublicationGrantId())) {
            return Optional.of("TRUST_NOT_CURRENT");
        }
        Skill skill = skillRepository.findById(task.getSkillId()).orElse(null);
        if (skill == null
                || skill.getStatus() != SkillStatus.ACTIVE
                || skill.isHidden()
                || !skill.isGithubSyncManaged()
                || skill.getLatestVersionId() == null) {
            return Optional.of("SKILL_NOT_ELIGIBLE");
        }
        if (reviewTaskRepository.existsBySkillIdAndRequestedVisibilityIsNotNullAndStatus(
                skill.getId(), ReviewTaskStatus.PENDING)) {
            return Optional.of("VISIBILITY_REQUEST_PENDING");
        }
        SkillVersion version = skillVersionRepository.findById(versionId).orElse(null);
        if (version == null
                || !Objects.equals(version.getSkillId(), skill.getId())
                || version.getStatus() != SkillVersionStatus.PENDING_REVIEW
                || version.getRequestedVisibility() != skill.getVisibility()
                || version.getGithubSyncIngestionId() == null) {
            return Optional.of("VERSION_NOT_ELIGIBLE");
        }
        SyncContext context = syncContext(task.getSkillId(), versionId, task.getGithubSyncIngestionId());
        if (!context.latest()) {
            return Optional.of("SUPERSEDED");
        }
        if (!context.hasPrevious() || !context.licensePresent() || !context.licenseUnchanged()) {
            return Optional.of("LICENSE_CHANGED");
        }
        if (!isCurrentSafeRound(versionId, scanTaskId)) {
            return Optional.of("SCAN_NOT_CURRENT_SAFE");
        }
        return Optional.empty();
    }

    private boolean isCurrentSafeRound(Long versionId, String scanTaskId) {
        return securityAuditRepository.findLatestActiveByVersionIdAndScannerType(versionId, ScannerType.SKILL_SCANNER)
                .filter(audit -> scanTaskId != null && scanTaskId.equals(audit.getTaskId()))
                .filter(audit -> audit.getScannedAt() != null)
                .filter(audit -> audit.getFailureReason() == null)
                .filter(audit -> audit.getVerdict() == SecurityVerdict.SAFE)
                .map(SecurityAudit::getIsSafe)
                .orElse(false);
    }

    private Optional<Long> resolveSourceId(UUID ingestionId) {
        return Optional.ofNullable(jdbc.query(
                "SELECT task.source_id FROM github_sync_task task "
                        + "JOIN github_sync_package_ingestion ingestion ON ingestion.task_id = task.id "
                        + "WHERE ingestion.id = ?",
                result -> result.next() ? result.getObject(1, Long.class) : null,
                ingestionId));
    }

    /**
     * The latest-target fence and the license fingerprint gate, evaluated against the committed
     * binding and the last published version of the same Skill.
     */
    private SyncContext syncContext(Long skillId, Long versionId, UUID ingestionId) {
        return jdbc.query("""
                SELECT (binding.latest_ingestion_id = ingestion.id) AS latest,
                       (ingestion.license_evidence_json ->> 'status') IN
                           ('RECOGNIZED', 'PRESENT_UNCLASSIFIED', 'PRESENT_UNPREVIEWABLE')
                           AS license_present,
                       prev.license_json IS NOT NULL AS has_previous,
                       (prev.license_json IS NOT NULL
                           AND prev.license_json = ingestion.license_evidence_json) AS license_unchanged
                FROM github_sync_package_ingestion ingestion
                JOIN github_source_skill_binding binding
                  ON binding.skill_id = ?
                 AND binding.latest_ingestion_id = ingestion.id
                LEFT JOIN LATERAL (
                    SELECT previous_ingestion.license_evidence_json AS license_json
                    FROM skill_version previous
                    JOIN github_sync_package_ingestion previous_ingestion
                      ON previous_ingestion.id = previous.github_sync_ingestion_id
                    WHERE previous.skill_id = ?
                      AND previous.status = 'PUBLISHED'
                      AND previous.id <> ?
                    ORDER BY previous.published_at DESC, previous.id DESC
                    LIMIT 1
                ) prev ON TRUE
                WHERE ingestion.id = ?
                FOR UPDATE OF binding
                """, result -> result.next() ? new SyncContext(
                        result.getBoolean("latest"),
                        result.getBoolean("license_present"),
                        result.getBoolean("has_previous"),
                        result.getBoolean("license_unchanged")) : new SyncContext(false, false, false, false),
                skillId, skillId, versionId, ingestionId);
    }

    private void fallBack(ReviewTask task, String reason, String scanTaskId) {
        boolean firstHandoff = !task.isAutoPublicationCancelled() || !task.isManualReviewNotified();
        handoff.handOff(task);
        if (!firstHandoff) {
            return;
        }
        auditLogService.record(null, "GITHUB_SYNC_AUTO_PUBLICATION_FALLBACK", "REVIEW_TASK", task.getId(),
                null, null, null, AuditDetail.builder()
                        .put("namespaceId", task.getNamespaceId())
                        .put("skillVersionId", task.getSkillVersionId())
                        .put("ingestionId", task.getGithubSyncIngestionId().toString())
                        .put("scanTaskId", scanTaskId)
                        .put("grantId", task.getAutoPublicationGrantId().toString())
                        .put("reason", reason)
                        .build());
        log.info("GitHub-sync automatic publication fell back to normal review [reviewTaskId={}, reason={}]",
                task.getId(), reason);
    }

    static final class SyncContext {
        private final boolean latest;
        private final boolean licensePresent;
        private final boolean hasPrevious;
        private final boolean licenseUnchanged;

        SyncContext(boolean latest, boolean licensePresent, boolean hasPrevious, boolean licenseUnchanged) {
            this.latest = latest;
            this.licensePresent = licensePresent;
            this.hasPrevious = hasPrevious;
            this.licenseUnchanged = licenseUnchanged;
        }

        boolean latest() { return latest; }
        boolean licensePresent() { return licensePresent; }
        boolean hasPrevious() { return hasPrevious; }
        boolean licenseUnchanged() { return licenseUnchanged; }
    }
}
