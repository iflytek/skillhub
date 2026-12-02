package com.iflytek.skillhub.dto.handover;

import com.iflytek.skillhub.domain.skill.handover.SkillHandoverKind;

import java.util.List;

/**
 * What the viewer may do with this Skill's handover, decided by the server so the UI never guesses
 * eligibility (REQ-HO-01, REQ-HO-09).
 *
 * <p>{@code pendingRequestId} is set while a request exists, which hides "start" and shows the
 * request state instead.
 */
public record SkillHandoverCapabilities(
        List<SkillHandoverKind> kinds,
        Long pendingRequestId) {
}
