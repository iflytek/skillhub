package com.iflytek.skillhub.domain.skill.conversion;

/**
 * Progress of one removal event (REQ-DEP-09).
 *
 * <p>{@code PENDING} while any item still needs work, {@code COMPLETED} once every item reached a
 * terminal state. The event itself never grants or denies access; it only groups the items and
 * gives the namespace screen something to show.
 */
public enum SkillConversionEventStatus {
    PENDING,
    COMPLETED
}
