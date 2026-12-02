package com.iflytek.skillhub.domain.skill.handover;

import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.skill.SkillOwnershipType;
import jakarta.persistence.*;

import java.time.Instant;

/**
 * A request to move responsibility for one Skill to another member (REQ-HO-03, REQ-HO-04).
 *
 * <p>The request snapshots the ownership it was created against. Completion happens in the
 * application service under the Skill lock; this entity only owns the one-way state transition.
 */
@Entity
@Table(name = "skill_handover_request")
public class SkillHandoverRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "skill_id", nullable = false)
    private Long skillId;

    @Column(name = "namespace_id", nullable = false)
    private Long namespaceId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SkillHandoverKind kind;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_ownership_type", nullable = false, length = 20)
    private SkillOwnershipType fromOwnershipType;

    @Column(name = "from_owner_id", length = 128)
    private String fromOwnerId;

    @Column(name = "from_maintainer_id", length = 128)
    private String fromMaintainerId;

    @Column(name = "from_ownership_revision", nullable = false)
    private int fromOwnershipRevision;

    @Column(name = "to_user_id", nullable = false, length = 128)
    private String toUserId;

    @Column(name = "initiated_by", nullable = false, length = 128)
    private String initiatedBy;

    @Column(columnDefinition = "TEXT")
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SkillHandoverStatus status;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "decided_by", length = 128)
    private String decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decision_note", columnDefinition = "TEXT")
    private String decisionNote;

    @Version
    @Column(nullable = false)
    private int version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected SkillHandoverRequest() {
    }

    public static SkillHandoverRequest start(Long skillId,
                                             Long namespaceId,
                                             SkillHandoverKind kind,
                                             SkillOwnershipType fromOwnershipType,
                                             String fromOwnerId,
                                             String fromMaintainerId,
                                             int fromOwnershipRevision,
                                             String toUserId,
                                             String initiatedBy,
                                             String reason,
                                             Instant now,
                                             Instant expiresAt) {
        SkillHandoverRequest request = new SkillHandoverRequest();
        request.skillId = skillId;
        request.namespaceId = namespaceId;
        request.kind = kind;
        request.fromOwnershipType = fromOwnershipType;
        request.fromOwnerId = fromOwnerId;
        request.fromMaintainerId = fromMaintainerId;
        request.fromOwnershipRevision = fromOwnershipRevision;
        request.toUserId = toUserId;
        request.initiatedBy = initiatedBy;
        request.reason = reason;
        request.status = SkillHandoverStatus.PENDING;
        request.expiresAt = expiresAt;
        request.createdAt = now;
        request.updatedAt = now;
        return request;
    }

    /** The recipient accepts; the caller has already re-checked every completion condition. */
    public void accept(String decidedBy, Instant now) {
        requirePending(now);
        decide(SkillHandoverStatus.ACCEPTED, decidedBy, null, now);
    }

    public void reject(String decidedBy, String note, Instant now) {
        requirePending(now);
        decide(SkillHandoverStatus.REJECTED, decidedBy, note, now);
    }

    public void cancel(String decidedBy, Instant now) {
        requirePending(now);
        decide(SkillHandoverStatus.CANCELLED, decidedBy, null, now);
    }

    /** Records that a completion re-check failed (REQ-HO-04); a decided request is left alone. */
    public void invalidate(String note, Instant now) {
        if (status != SkillHandoverStatus.PENDING) {
            return;
        }
        decide(SkillHandoverStatus.INVALIDATED, null, note, now);
    }

    /** Marks an overdue request EXPIRED. Safe to call when already decided or not yet due. */
    public void expire(Instant now) {
        if (status != SkillHandoverStatus.PENDING || now.isBefore(expiresAt)) {
            return;
        }
        decide(SkillHandoverStatus.EXPIRED, null, null, now);
    }

    public boolean isPending() {
        return status == SkillHandoverStatus.PENDING;
    }

    public boolean isExpired(Instant now) {
        return status == SkillHandoverStatus.PENDING && !now.isBefore(expiresAt);
    }

    private void requirePending(Instant now) {
        if (status != SkillHandoverStatus.PENDING) {
            throw new DomainConflictException("error.skill.handover.notPending");
        }
        if (!now.isBefore(expiresAt)) {
            decide(SkillHandoverStatus.EXPIRED, null, null, now);
            throw new DomainConflictException("error.skill.handover.expired");
        }
    }

    private void decide(SkillHandoverStatus next, String by, String note, Instant now) {
        this.status = next;
        this.decidedBy = by;
        this.decisionNote = note;
        this.decidedAt = now;
        this.updatedAt = now;
    }

    public Long getId() {
        return id;
    }

    public Long getSkillId() {
        return skillId;
    }

    public Long getNamespaceId() {
        return namespaceId;
    }

    public SkillHandoverKind getKind() {
        return kind;
    }

    public SkillOwnershipType getFromOwnershipType() {
        return fromOwnershipType;
    }

    public String getFromOwnerId() {
        return fromOwnerId;
    }

    public String getFromMaintainerId() {
        return fromMaintainerId;
    }

    public int getFromOwnershipRevision() {
        return fromOwnershipRevision;
    }

    public String getToUserId() {
        return toUserId;
    }

    public String getInitiatedBy() {
        return initiatedBy;
    }

    public String getReason() {
        return reason;
    }

    public SkillHandoverStatus getStatus() {
        return status;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public String getDecidedBy() {
        return decidedBy;
    }

    public Instant getDecidedAt() {
        return decidedAt;
    }

    public String getDecisionNote() {
        return decisionNote;
    }

    public int getVersion() {
        return version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
