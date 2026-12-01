package com.iflytek.skillhub.domain.skill.conversion;

/**
 * Lifecycle of one recorded conversion item (REQ-DEP-09).
 *
 * <p>{@code PENDING} is the only state that restricts the recorded responsibility. {@code DONE}
 * and {@code SKIPPED_CHANGED} never restrict anything, so a retry after a later valid assignment
 * cannot take rights away from the new holder.
 */
public enum SkillConversionItemStatus {
    PENDING,
    DONE,
    SKIPPED_CHANGED,
    FAILED
}
