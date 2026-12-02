package com.iflytek.skillhub.domain.skill.conversion;

/**
 * A still-pending conversion item's restriction on one Skill (REQ-DEP-09).
 *
 * <p>The recorded user keeps the responsibility only while the item is pending and the Skill's
 * {@code ownershipRevision} still equals the recorded revision. Any later valid handover,
 * governance assignment or conversion advances the revision and ends it.
 */
public record SkillConversionRestriction(
        Long skillId,
        String userId,
        SkillConversionResponsibility responsibility,
        int ownershipRevision) {
}
