package com.iflytek.skillhub.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record OrganizationLoginPolicyBreakGlassRequest(
        @NotBlank @Size(max = 500) String reason
) {
}
