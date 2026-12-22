package com.iflytek.skillhub.dto;

import jakarta.validation.constraints.NotNull;

public record OrganizationLoginPolicyUpdateRequest(
        @NotNull Boolean enabled,
        @NotNull Long expectedVersion
) {
}
