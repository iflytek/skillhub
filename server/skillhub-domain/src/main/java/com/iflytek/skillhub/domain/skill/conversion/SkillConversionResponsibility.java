package com.iflytek.skillhub.domain.skill.conversion;

/**
 * What a removal event takes away from one Skill (REQ-DEP-08).
 *
 * <p>A user-owned Skill becomes namespace-owned with no maintainer; a maintainer assignment is
 * cleared with no replacement. The two are separate items because one Skill can appear twice:
 * owned by the removed user and also maintained by them.
 */
public enum SkillConversionResponsibility {
    OWNER,
    MAINTAINER
}
