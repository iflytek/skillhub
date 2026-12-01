package com.iflytek.skillhub.domain.skill.conversion;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * One responsibility a removal event has to convert (REQ-DEP-08, REQ-DEP-09).
 *
 * <p>{@code ownershipRevision} is the revision seen at removal. The worker compares it with the
 * Skill's current revision before touching anything, so a later handover or governance assignment
 * makes the item {@code SKIPPED_CHANGED} instead of clearing the new holder's rights.
 */
@Entity
@Table(name = "skill_ownership_conversion_item")
public class SkillOwnershipConversionItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "conversion_id", nullable = false)
    private Long conversionId;

    @Column(name = "skill_id", nullable = false)
    private Long skillId;

    @Column(name = "namespace_id", nullable = false)
    private Long namespaceId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SkillConversionResponsibility responsibility;

    @Column(name = "ownership_revision", nullable = false)
    private int ownershipRevision;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SkillConversionItemStatus status;

    @Column(name = "failure_reason", columnDefinition = "TEXT")
    private String failureReason;

    @Column(name = "processed_at")
    private Instant processedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected SkillOwnershipConversionItem() {
    }

    public SkillOwnershipConversionItem(Long conversionId,
                                        Long skillId,
                                        Long namespaceId,
                                        SkillConversionResponsibility responsibility,
                                        int ownershipRevision) {
        this.conversionId = conversionId;
        this.skillId = skillId;
        this.namespaceId = namespaceId;
        this.responsibility = responsibility;
        this.ownershipRevision = ownershipRevision;
        this.status = SkillConversionItemStatus.PENDING;
        this.createdAt = Instant.now();
        this.updatedAt = this.createdAt;
    }

    public Long getId() {
        return id;
    }

    public Long getConversionId() {
        return conversionId;
    }

    public Long getSkillId() {
        return skillId;
    }

    public Long getNamespaceId() {
        return namespaceId;
    }

    public SkillConversionResponsibility getResponsibility() {
        return responsibility;
    }

    public int getOwnershipRevision() {
        return ownershipRevision;
    }

    public SkillConversionItemStatus getStatus() {
        return status;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public Instant getProcessedAt() {
        return processedAt;
    }

    /** Marks the item done without touching anything else. */
    public void markDone(Instant now) {
        this.status = SkillConversionItemStatus.DONE;
        this.processedAt = now;
        this.updatedAt = now;
    }

    /** The Skill changed after removal, so this item no longer applies to anything. */
    public void markSkippedChanged(Instant now) {
        this.status = SkillConversionItemStatus.SKIPPED_CHANGED;
        this.processedAt = now;
        this.updatedAt = now;
    }

    /** Conversion failed; the item stays retryable and keeps restricting the recorded rights. */
    public void markFailed(String reason, Instant now) {
        this.status = SkillConversionItemStatus.FAILED;
        this.failureReason = reason;
        this.processedAt = now;
        this.updatedAt = now;
    }

    /** A retry picks a failed item up again. */
    public void resetToPending(Instant now) {
        this.status = SkillConversionItemStatus.PENDING;
        this.failureReason = null;
        this.processedAt = null;
        this.updatedAt = now;
    }
}
