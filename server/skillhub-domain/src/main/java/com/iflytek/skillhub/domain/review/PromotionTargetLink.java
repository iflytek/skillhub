package com.iflytek.skillhub.domain.review;

import com.iflytek.skillhub.domain.skill.Skill;
import java.util.Objects;

/**
 * Validates the immutable link between a source Skill and its promoted global copy
 * (REQ-OM-05/REQ-OM-09). Operational authorization and target lifecycle checks stay in the
 * calling service.
 */
final class PromotionTargetLink {
    private PromotionTargetLink() {
    }

    static boolean matches(PromotionRequest initial, Skill source, Skill target) {
        if (initial == null || source == null || target == null
                || initial.getStatus() != ReviewTaskStatus.APPROVED
                || initial.getSourceSkillId() == null
                || initial.getTargetSkillId() == null
                || initial.getTargetNamespaceId() == null) {
            return false;
        }
        if (!initial.getSourceSkillId().equals(source.getId())
                || !initial.getSourceSkillId().equals(target.getSourceSkillId())
                || !initial.getTargetSkillId().equals(target.getId())
                || !initial.getTargetNamespaceId().equals(target.getNamespaceId())
                || !Objects.equals(source.getSlug(), target.getSlug())) {
            return false;
        }
        // A namespace-owned source takes responsibility with the source itself; the copy's
        // historical USER owner is attribution only and must not be compared with ownerId=null.
        return source.isNamespaceOwned()
                || (source.getOwnerId() != null && source.getOwnerId().equals(target.getOwnerId()));
    }
}
