package com.iflytek.skillhub.domain.event;

import java.time.Instant;

/**
 * The responsible user of a Skill changed through conversion, handover or governance
 * (REQ-DEP-03, REQ-DEP-08).
 *
 * <p>Consumers re-index the Skill and skip automatic approval of applications that were accepted
 * before the change. {@code ownerId} and {@code maintainerId} are the values after the change.
 */
public record SkillResponsibilityChangedEvent(
        Long skillId,
        Long namespaceId,
        String ownerId,
        String maintainerId,
        Instant occurredAt) {
}
