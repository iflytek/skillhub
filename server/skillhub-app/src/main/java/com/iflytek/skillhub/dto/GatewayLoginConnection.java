package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.auth.connection.gateway.GatewayConnectionConfiguration;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class GatewayLoginConnection {
    private GatewayLoginConnection() {}

    public record CreateGatewayConnection(@NotBlank @Size(max = 128) String displayName,
                                          @NotNull GatewayConnectionConfiguration configuration) {}
    public record ReviseGatewayConnection(@NotBlank @Size(max = 64) String expectedRevisionId,
                                          @NotNull GatewayConnectionConfiguration configuration) {}
}
