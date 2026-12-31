package com.iflytek.skillhub.domain.eval;

import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

/**
 * Evaluation task aggregate bound to a pinned Skill version and dataset.
 *
 * <p>{@code datasetId} may be supplied at creation time (for {@code custom} or existing
 * {@code auto} datasets) or bound during {@code PREPARING} when an {@code auto} dataset
 * is generated on demand, and is required before advancing to {@code QUEUED}.
 */
@Entity
@Table(name = "eval_task")
public class EvalTask {

    public static final int DEFAULT_TIMEOUT_SECONDS = 300;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "namespace_id", nullable = false)
    private Long namespaceId;

    @Column(name = "skill_id", nullable = false)
    private Long skillId;

    @Column(name = "skill_version_id", nullable = false)
    private Long skillVersionId;

    @Column(name = "skill_version", nullable = false, length = 64)
    private String skillVersion;

    @Column(name = "dataset_id")
    private Long datasetId;

    @Column(name = "runtime_type", nullable = false, length = 64)
    private String runtimeType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private EvalTaskStatus status = EvalTaskStatus.PENDING;

    @Column(name = "status_reason", columnDefinition = "TEXT")
    private String statusReason;

    @Column(name = "container_id", length = 128)
    private String containerId;

    @Column(name = "timeout_seconds", nullable = false)
    private Integer timeoutSeconds = DEFAULT_TIMEOUT_SECONDS;

    @Column(name = "cancel_requested", nullable = false)
    private boolean cancelRequested;

    @Column(name = "report_id")
    private Long reportId;

    @Column(name = "created_by", nullable = false, length = 128)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long optimisticVersion;

    protected EvalTask() {
    }

    private EvalTask(Long namespaceId,
                     Long skillId,
                     Long skillVersionId,
                     String skillVersion,
                     Long datasetId,
                     String runtimeType,
                     int timeoutSeconds,
                     String createdBy,
                     Instant now) {
        this.namespaceId = Objects.requireNonNull(namespaceId, "namespaceId must not be null");
        this.skillId = Objects.requireNonNull(skillId, "skillId must not be null");
        this.skillVersionId = Objects.requireNonNull(skillVersionId, "skillVersionId must not be null");
        this.skillVersion = requireNonBlank(skillVersion, "skillVersion");
        this.datasetId = datasetId;
        this.runtimeType = requireNonBlank(runtimeType, "runtimeType");
        if (timeoutSeconds <= 0) {
            throw new IllegalArgumentException("timeoutSeconds must be positive");
        }
        this.timeoutSeconds = timeoutSeconds;
        this.status = EvalTaskStatus.PENDING;
        this.cancelRequested = false;
        this.createdBy = requireNonBlank(createdBy, "createdBy");
        this.createdAt = Objects.requireNonNull(now, "now must not be null");
        this.updatedAt = now;
    }

    public static EvalTask create(Long namespaceId,
                                  Long skillId,
                                  Long skillVersionId,
                                  String skillVersion,
                                  Long datasetId,
                                  String runtimeType,
                                  int timeoutSeconds,
                                  String createdBy,
                                  Instant now) {
        return new EvalTask(
                namespaceId,
                skillId,
                skillVersionId,
                skillVersion,
                datasetId,
                runtimeType,
                timeoutSeconds,
                createdBy,
                now
        );
    }

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now(Clock.systemUTC());
        if (createdAt == null) {
            createdAt = now;
        }
        if (updatedAt == null) {
            updatedAt = createdAt;
        }
    }

    /**
     * Binds or confirms the dataset ID while the task is still in {@code PENDING} or {@code PREPARING}.
     */
    public void bindDataset(Long datasetId, Instant now) {
        Objects.requireNonNull(datasetId, "datasetId must not be null");
        Objects.requireNonNull(now, "now must not be null");
        if (status != EvalTaskStatus.PENDING && status != EvalTaskStatus.PREPARING) {
            throw new DomainConflictException("error.eval.task.datasetBindNotAllowed", id, status);
        }
        if (this.datasetId != null && !this.datasetId.equals(datasetId)) {
            throw new DomainConflictException("error.eval.task.datasetAlreadyBound", id, this.datasetId);
        }
        this.datasetId = datasetId;
        this.updatedAt = now;
    }

    public void markPreparing(Instant now) {
        transitionTo(EvalTaskStatus.PREPARING, null, now);
    }

    public void markQueued(Instant now) {
        if (this.datasetId == null) {
            throw new DomainConflictException("error.eval.task.datasetRequired", id);
        }
        transitionTo(EvalTaskStatus.QUEUED, null, now);
    }

    public void markRunning(String containerId, Instant now) {
        transitionTo(EvalTaskStatus.RUNNING, null, now);
        if (containerId != null && !containerId.isBlank()) {
            this.containerId = containerId.trim();
        }
        if (this.startedAt == null) {
            this.startedAt = now;
        }
    }

    public void markScoring(Instant now) {
        transitionTo(EvalTaskStatus.SCORING, null, now);
    }

    /**
     * Validates both transition eligibility and report-ID consistency before mutating any field,
     * ensuring a failed call never leaves dirty state on a managed JPA entity.
     */
    public void markSucceeded(Long reportId, Instant now) {
        Objects.requireNonNull(reportId, "reportId must not be null");
        Objects.requireNonNull(now, "now must not be null");
        if (!status.canTransitionTo(EvalTaskStatus.SUCCEEDED)) {
            throw new DomainConflictException("error.eval.task.invalidTransition",
                    id, status, EvalTaskStatus.SUCCEEDED);
        }
        if (this.reportId != null && !this.reportId.equals(reportId)) {
            throw new DomainConflictException("error.eval.task.reportAlreadyAttached", id, this.reportId);
        }
        this.reportId = reportId;
        this.status = EvalTaskStatus.SUCCEEDED;
        this.statusReason = null;
        this.finishedAt = now;
        this.updatedAt = now;
    }

    public void markFailed(String reason, Instant now) {
        transitionTo(EvalTaskStatus.FAILED, requireNonBlank(reason, "reason"), now);
        this.finishedAt = now;
    }

    public void markTimeout(String reason, Instant now) {
        transitionTo(EvalTaskStatus.TIMEOUT, requireNonBlank(reason, "reason"), now);
        this.finishedAt = now;
    }

    public void markCancelled(String reason, Instant now) {
        String effectiveReason = (reason == null || reason.isBlank()) ? "cancelled by user" : reason.trim();
        transitionTo(EvalTaskStatus.CANCELLED, effectiveReason, now);
        this.cancelRequested = true;
        this.finishedAt = now;
    }

    /**
     * Idempotent cooperative cancel request for active tasks.
     */
    public void requestCancel(Instant now) {
        Objects.requireNonNull(now, "now must not be null");
        if (isActive()) {
            this.cancelRequested = true;
            this.updatedAt = now;
        }
    }

    /**
     * Idempotently binds a generated report ID while the task is in {@code SCORING} or
     * {@code SUCCEEDED}. Re-attaching the same report ID is a no-op; attempting to attach
     * in an earlier state or overwrite with a different report ID raises a domain conflict.
     */
    public void attachReportId(Long reportId) {
        Objects.requireNonNull(reportId, "reportId must not be null");
        if (status != EvalTaskStatus.SCORING && status != EvalTaskStatus.SUCCEEDED) {
            throw new DomainConflictException("error.eval.task.reportAttachNotAllowed", id, status);
        }
        if (this.reportId != null && !this.reportId.equals(reportId)) {
            throw new DomainConflictException("error.eval.task.reportAlreadyAttached", id, this.reportId);
        }
        this.reportId = reportId;
    }

    public boolean isActive() {
        return status.isActive();
    }

    public boolean isTerminal() {
        return status.isTerminal();
    }

    private void transitionTo(EvalTaskStatus target, String reason, Instant now) {
        Objects.requireNonNull(target, "target status must not be null");
        Objects.requireNonNull(now, "now must not be null");
        if (!status.canTransitionTo(target)) {
            throw new DomainConflictException("error.eval.task.invalidTransition", id, status, target);
        }
        this.status = target;
        this.statusReason = reason;
        this.updatedAt = now;
    }

    private static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }

    public Long getId() {
        return id;
    }

    public Long getNamespaceId() {
        return namespaceId;
    }

    public Long getSkillId() {
        return skillId;
    }

    public Long getSkillVersionId() {
        return skillVersionId;
    }

    public String getSkillVersion() {
        return skillVersion;
    }

    public Long getDatasetId() {
        return datasetId;
    }

    public String getRuntimeType() {
        return runtimeType;
    }

    public EvalTaskStatus getStatus() {
        return status;
    }

    public String getStatusReason() {
        return statusReason;
    }

    public String getContainerId() {
        return containerId;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds == null ? DEFAULT_TIMEOUT_SECONDS : timeoutSeconds;
    }

    public boolean isCancelRequested() {
        return cancelRequested;
    }

    public Long getReportId() {
        return reportId;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Long getOptimisticVersion() {
        return optimisticVersion;
    }
}
