package com.iflytek.skillhub.domain.skill.handover;

/**
 * Why a handover was started (REQ-HO-01).
 */
public enum SkillHandoverKind {
    /** The responsible user hands the Skill to another member. */
    VOLUNTARY,
    /** A namespace OWNER recovers a user-owned Skill whose owner left or is disabled. */
    RECOVERY,
    /** A namespace OWNER or ADMIN assigns a namespace-owned Skill. */
    GOVERNANCE
}
