package com.iflytek.skillhub.domain.event;

import com.iflytek.skillhub.domain.skill.handover.SkillHandoverKind;

import java.time.Instant;

/** A pending handover request is visible to its recipient (REQ-HO-07). */
public record SkillHandoverRequestedEvent(
        Long requestId,
        Long skillId,
        Long namespaceId,
        SkillHandoverKind kind,
        String initiatorId,
        String recipientId,
        Instant occurredAt) {
}
