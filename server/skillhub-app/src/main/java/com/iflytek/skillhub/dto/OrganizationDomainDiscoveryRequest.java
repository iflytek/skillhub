package com.iflytek.skillhub.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

public record OrganizationDomainDiscoveryRequest(@NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Boolean enabled) {}
