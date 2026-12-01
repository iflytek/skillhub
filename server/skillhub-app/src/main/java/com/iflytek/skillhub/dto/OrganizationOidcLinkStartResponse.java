package com.iflytek.skillhub.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record OrganizationOidcLinkStartResponse(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String authorizationUrl
) {
    @Override
    public String toString() {
        return "OrganizationOidcLinkStartResponse[REDACTED]";
    }
}
