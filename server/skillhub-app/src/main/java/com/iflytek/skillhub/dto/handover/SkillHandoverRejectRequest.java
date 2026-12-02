package com.iflytek.skillhub.dto.handover;

import jakarta.validation.constraints.Size;

/** Optional note recorded when the recipient rejects a handover. */
public record SkillHandoverRejectRequest(@Size(max = 4000) String note) {
}
