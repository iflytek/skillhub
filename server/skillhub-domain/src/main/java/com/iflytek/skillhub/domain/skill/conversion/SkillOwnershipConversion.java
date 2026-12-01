package com.iflytek.skillhub.domain.skill.conversion;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * One removal event: who was removed, by whom, and why (REQ-DEP-08).
 *
 * <p>The event is written in the same transaction as the membership deletion and the item
 * registration, so either all three exist or none does (REQ-DEP-09).
 */
@Entity
@Table(name = "skill_ownership_conversion")
public class SkillOwnershipConversion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "namespace_id", nullable = false)
    private Long namespaceId;

    @Column(name = "removed_user_id", nullable = false, length = 128)
    private String removedUserId;

    @Column(name = "operator_id", nullable = false, length = 128)
    private String operatorId;

    @Column(nullable = false, length = 40)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SkillConversionEventStatus status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected SkillOwnershipConversion() {
    }

    public SkillOwnershipConversion(Long namespaceId, String removedUserId, String operatorId, String reason) {
        this.namespaceId = namespaceId;
        this.removedUserId = removedUserId;
        this.operatorId = operatorId;
        this.reason = reason;
        this.status = SkillConversionEventStatus.PENDING;
        this.createdAt = Instant.now();
        this.updatedAt = this.createdAt;
    }

    public Long getId() {
        return id;
    }

    public Long getNamespaceId() {
        return namespaceId;
    }

    public String getRemovedUserId() {
        return removedUserId;
    }

    public String getOperatorId() {
        return operatorId;
    }

    public String getReason() {
        return reason;
    }

    public SkillConversionEventStatus getStatus() {
        return status;
    }

    public void setStatus(SkillConversionEventStatus status) {
        this.status = status;
        this.updatedAt = Instant.now();
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
