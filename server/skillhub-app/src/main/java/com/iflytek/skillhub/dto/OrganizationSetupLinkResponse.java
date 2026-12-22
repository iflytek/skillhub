package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record OrganizationSetupLinkResponse(
        String id,
        String organizationId,
        List<String> scopes,
        String recipientLabel,
        Instant expiresAt,
        Instant revokedAt,
        Instant createdAt,
        Instant lastUsedAt,
        Instant redeemedAt,
        String createdBy,
        String status,
        String token
) {
}
