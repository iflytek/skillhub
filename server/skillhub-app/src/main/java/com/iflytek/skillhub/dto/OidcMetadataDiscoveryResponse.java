package com.iflytek.skillhub.dto;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(name = "OidcMetadataDiscoveryResponse")
public record OidcMetadataDiscoveryResponse(
        @Schema(requiredMode = REQUIRED) String issuer,
        @Schema(requiredMode = REQUIRED) String authorizationEndpoint,
        @Schema(requiredMode = REQUIRED) String tokenEndpoint,
        @Schema(requiredMode = REQUIRED) String jwksUri
) {}
