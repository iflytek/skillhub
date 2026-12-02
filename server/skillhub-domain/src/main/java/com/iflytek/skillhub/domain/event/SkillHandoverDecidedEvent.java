package com.iflytek.skillhub.domain.event;

import com.iflytek.skillhub.domain.skill.handover.SkillHandoverKind;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus;

import java.time.Instant;

/** A handover request left PENDING; {@code previousResponsibleId} is the pre-completion responsible user. */
public record SkillHandoverDecidedEvent(
        Long requestId,
        Long skillId,
        Long namespaceId,
        SkillHandoverKind kind,
        SkillHandoverStatus status,
        String initiatorId,
        String recipientId,
        String previousResponsibleId,
        Instant occurredAt) {
}
