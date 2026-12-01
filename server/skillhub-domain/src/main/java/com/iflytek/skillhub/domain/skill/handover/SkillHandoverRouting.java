package com.iflytek.skillhub.domain.skill.handover;

/**
 * The immutable fields a decision needs before the request row itself is locked.
 *
 * <p>Read as a projection so the entity does not enter the persistence context unlocked: a later
 * {@code PESSIMISTIC_WRITE} read of the same row would otherwise fail with an optimistic-lock error
 * when another transaction committed in between.
 */
public record SkillHandoverRouting(Long namespaceId, String fromOwnerId, String fromMaintainerId) {
}
