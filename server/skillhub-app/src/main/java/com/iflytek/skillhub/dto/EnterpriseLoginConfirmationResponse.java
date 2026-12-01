package com.iflytek.skillhub.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record EnterpriseLoginConfirmationResponse(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String organizationName,
        @Schema(nullable = true) String accountName,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean linking
) {}
