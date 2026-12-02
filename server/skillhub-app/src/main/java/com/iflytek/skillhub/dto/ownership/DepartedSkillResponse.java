package com.iflytek.skillhub.dto.ownership;

import com.iflytek.skillhub.domain.skill.Skill;

/**
 * One Skill in the namespace ownership lists (REQ-DEP-05, REQ-DEP-06).
 *
 * <p>Used for both the remediation list (a departed user still owns it) and the
 * "no maintainer" list (namespace-owned, nobody responsible).
 */
public record DepartedSkillResponse(
        Long skillId,
        String slug,
        String displayName,
        String namespaceSlug,
        Long namespaceId,
        String ownershipType,
        String ownerId,
        String maintainerId,
        String visibility,
        String status,
        boolean hidden) {

    public static DepartedSkillResponse from(Skill skill, String namespaceSlug) {
        return new DepartedSkillResponse(
                skill.getId(),
                skill.getSlug(),
                skill.getDisplayName(),
                namespaceSlug,
                skill.getNamespaceId(),
                skill.getOwnershipType().name(),
                skill.getOwnerId(),
                skill.getMaintainerId(),
                skill.getVisibility().name(),
                skill.getStatus().name(),
                skill.isHidden());
    }
}
