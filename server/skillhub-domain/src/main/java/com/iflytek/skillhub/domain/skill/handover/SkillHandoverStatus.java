package com.iflytek.skillhub.domain.skill.handover;

/**
 * Lifecycle of a handover request (REQ-HO-03).
 *
 * <p>Only {@link #PENDING} can change, and only once.
 */
public enum SkillHandoverStatus {
    PENDING,
    ACCEPTED,
    REJECTED,
    CANCELLED,
    EXPIRED,
    INVALIDATED
}
