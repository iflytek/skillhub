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
 * Evaluation dataset aggregate supporting both {@code USER_PROVIDED} ({@code custom}) and
 * {@code MODEL_GENERATED} ({@code auto}) sources under a shared schema version.
 */
@Entity
@Table(name = "eval_dataset")
public class EvalDataset {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "namespace_id", nullable = false)
    private Long namespaceId;

    @Column(name = "skill_id", nullable = false)
    private Long skillId;

    @Column(nullable = false, length = 128)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private DatasetSource source;

    @Column(name = "schema_version", nullable = false, length = 32)
    private String schemaVersion;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private DatasetStatus status = DatasetStatus.DRAFT;

    @Column(name = "snapshot_uri", length = 768)
    private String snapshotUri;

    @Column(name = "case_count", nullable = false)
    private Integer caseCount = 0;

    @Column(name = "created_by", nullable = false, length = 128)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "frozen_at")
    private Instant frozenAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long optimisticVersion;

    protected EvalDataset() {
    }

    private EvalDataset(Long namespaceId,
                        Long skillId,
                        String name,
                        DatasetSource source,
                        String schemaVersion,
                        String createdBy,
                        Instant now) {
        this.namespaceId = Objects.requireNonNull(namespaceId, "namespaceId must not be null");
        this.skillId = Objects.requireNonNull(skillId, "skillId must not be null");
        this.name = requireNonBlank(name, "name");
        this.source = Objects.requireNonNull(source, "source must not be null");
        this.schemaVersion = requireNonBlank(schemaVersion, "schemaVersion");
        this.status = DatasetStatus.DRAFT;
        this.caseCount = 0;
        this.createdBy = requireNonBlank(createdBy, "createdBy");
        this.createdAt = Objects.requireNonNull(now, "now must not be null");
        this.updatedAt = now;
    }

    public static EvalDataset createDraft(Long namespaceId,
                                          Long skillId,
                                          String name,
                                          DatasetSource source,
                                          String schemaVersion,
                                          String createdBy,
                                          Instant now) {
        return new EvalDataset(namespaceId, skillId, name, source, schemaVersion, createdBy, now);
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
     * Marks a draft dataset as schema-validated with the verified number of test cases.
     */
    public void markValidated(int validatedCaseCount, Instant now) {
        Objects.requireNonNull(now, "now must not be null");
        if (status == DatasetStatus.FROZEN) {
            throw new DomainConflictException("error.eval.dataset.alreadyFrozen", id);
        }
        if (validatedCaseCount <= 0) {
            throw new IllegalArgumentException("validatedCaseCount must be positive");
        }
        this.caseCount = validatedCaseCount;
        this.status = DatasetStatus.VALIDATED;
        this.updatedAt = now;
    }

    /**
     * Freezes a validated dataset into an immutable snapshot stored at {@code snapshotUri}.
     */
    public void freeze(String snapshotUri, Instant now) {
        Objects.requireNonNull(now, "now must not be null");
        if (status == DatasetStatus.FROZEN) {
            throw new DomainConflictException("error.eval.dataset.alreadyFrozen", id);
        }
        if (status != DatasetStatus.VALIDATED) {
            throw new DomainConflictException("error.eval.dataset.notValidated", id, status);
        }
        this.snapshotUri = requireNonBlank(snapshotUri, "snapshotUri");
        this.frozenAt = now;
        this.updatedAt = now;
        this.status = DatasetStatus.FROZEN;
    }

    public boolean isFrozen() {
        return status.isFrozen();
    }

    public String displayType() {
        return source.displayType();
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

    public String getName() {
        return name;
    }

    public DatasetSource getSource() {
        return source;
    }

    public String getSchemaVersion() {
        return schemaVersion;
    }

    public DatasetStatus getStatus() {
        return status;
    }

    public String getSnapshotUri() {
        return snapshotUri;
    }

    public int getCaseCount() {
        return caseCount == null ? 0 : caseCount;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getFrozenAt() {
        return frozenAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Long getOptimisticVersion() {
        return optimisticVersion;
    }
}
