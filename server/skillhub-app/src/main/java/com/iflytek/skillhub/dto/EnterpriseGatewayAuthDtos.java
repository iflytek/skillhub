package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Purpose;
import com.iflytek.skillhub.service.SamlOriginalAccountProofService.Method;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class EnterpriseGatewayAuthDtos {
    private EnterpriseGatewayAuthDtos() {}

    public record GatewayTrialRequest(@NotBlank @Size(max = 128) String revision, @Size(max = 2048) String returnTo) {}
    public record GatewayPrepareRequest(@NotNull Method method,
            @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
            @Schema(accessMode = Schema.AccessMode.WRITE_ONLY, format = "password") @Size(max = 1024) String currentPassword) {
        @Override public String toString() { return "GatewayPrepareRequest[" + method + "]"; }
    }
    public record GatewayAuthorizationResponse(@NotNull String authorizationUrl) {
        @Override public String toString() { return "GatewayAuthorizationResponse[redacted]"; }
    }
    public record GatewaySelfLinkOption(@NotNull String connectionId, @NotNull String displayName,
                                     boolean passwordAvailable, boolean oidcAvailable) {}
    public record GatewayConfirmationResponse(@NotNull Purpose purpose, @NotNull String organizationName,
            @NotNull String connectionName, @NotNull String subjectSummary, String currentUserId, String currentAccountName, @NotNull String returnTo) {}
    public record GatewayCompletionResponse(@NotNull String returnTo) {}
}
