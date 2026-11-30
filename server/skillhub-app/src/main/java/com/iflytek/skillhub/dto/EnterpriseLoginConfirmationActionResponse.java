package com.iflytek.skillhub.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record EnterpriseLoginConfirmationActionResponse(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String redirectTo
) {}
