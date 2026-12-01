package com.iflytek.skillhub.domain.skill;

/** Decides whether a skill's owner may still rely on ownership to read the skill's internal content. */
@FunctionalInterface
public interface SkillOwnerAccess {

    /**
     * Owners keep this access outside TEAM namespaces. In a TEAM namespace they keep it only while they are
     * current members: neither current nor past ownership outlasts membership.
     */
    boolean ownerRetainsAccess(Skill skill);

    /**
     * Whether {@code userId} is the Skill's responsible user (owner, or maintainer of a namespace-owned
     * Skill) and may still act. The default keeps owner-only behaviour for lambdas and test doubles; the
     * policy overrides it with maintainer support and namespace-owned responsibilities.
     */
    default boolean isResponsible(Skill skill, String userId) {
        return userId != null && userId.equals(skill.getOwnerId()) && ownerRetainsAccess(skill);
    }
}
