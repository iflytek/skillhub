package com.iflytek.skillhub.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public record OrganizationOidcLinkOptionsResponse(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<Connection> connections
) {
    public record Connection(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String publicHandle,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String displayName
    ) {}
}
