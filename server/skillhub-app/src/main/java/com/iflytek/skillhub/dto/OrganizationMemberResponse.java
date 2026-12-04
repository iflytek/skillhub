package com.iflytek.skillhub.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

public record OrganizationMemberResponse(
        String id,
        String userId,
        String displayName,
        String status,
        long authorityVersion,
        Instant createdAt,
        List<OrganizationRoleBindingResponse> roles,
        @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) boolean directoryManaged
) {
}
