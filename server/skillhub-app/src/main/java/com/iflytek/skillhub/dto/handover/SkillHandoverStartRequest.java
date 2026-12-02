package com.iflytek.skillhub.dto.handover;

import com.iflytek.skillhub.domain.skill.handover.SkillHandoverKind;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Starts a handover or governance reassignment for one Skill (REQ-HO-01). */
public record SkillHandoverStartRequest(
        @NotNull SkillHandoverKind kind,
        @NotBlank @Size(max = 128) String toUserId,
        @Size(max = 4000) String reason) {
}
