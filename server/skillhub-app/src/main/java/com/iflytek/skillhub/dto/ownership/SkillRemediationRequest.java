package com.iflytek.skillhub.dto.ownership;

/**
 * Operator input for an explicit historical conversion (REQ-DEP-05).
 *
 * <p>The reason is optional in the request but always recorded in the audit detail; it is how a
 * later reviewer learns why a Skill's ownership changed.
 */
public record SkillRemediationRequest(String reason) {
}
