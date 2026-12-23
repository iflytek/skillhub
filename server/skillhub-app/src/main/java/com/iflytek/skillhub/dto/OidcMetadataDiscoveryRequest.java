package com.iflytek.skillhub.dto;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

@Schema(name = "OidcMetadataDiscoveryRequest")
public record OidcMetadataDiscoveryRequest(
        @Schema(requiredMode = REQUIRED) @NotBlank String metadataUrl
) {}
