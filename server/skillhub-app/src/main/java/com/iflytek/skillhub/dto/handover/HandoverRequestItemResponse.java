package com.iflytek.skillhub.dto.handover;

import com.iflytek.skillhub.domain.skill.handover.SkillHandoverKind;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus;

import java.time.Instant;

/**
 * One handover request as shown to a participant (REQ-HO-02, REQ-HO-03).
 *
 * <p>Carries the Skill facts the recipient must see before accepting: name, namespace, visibility,
 * archived or hidden state and the linked global copy. Eligibility flags are computed per viewer.
 */
public record HandoverRequestItemResponse(
        Long id,
        Long skillId,
        String skillName,
        String skillSlug,
        String namespaceSlug,
        SkillHandoverKind kind,
        SkillHandoverStatus status,
        String reason,
        String initiatedBy,
        String initiatedByName,
        String toUserId,
        String toUserDisplayName,
        Instant expiresAt,
        Instant createdAt,
        Instant decidedAt,
        String skillVisibility,
        String skillStatus,
        boolean skillHidden,
        String globalCopyNamespace,
        String globalCopySlug,
        boolean canDecide,
        boolean canCancel) {
}
