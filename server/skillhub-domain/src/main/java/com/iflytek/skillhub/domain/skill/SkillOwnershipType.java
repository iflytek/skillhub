package com.iflytek.skillhub.domain.skill;

/**
 * Whether a Skill belongs to a user or to its namespace (REQ-OM-01).
 *
 * <p>Namespace ownership is a real relationship, not a synthetic user. A namespace-owned Skill has
 * no owner user and at most one maintainer.
 */
public enum SkillOwnershipType {
    USER,
    NAMESPACE
}
