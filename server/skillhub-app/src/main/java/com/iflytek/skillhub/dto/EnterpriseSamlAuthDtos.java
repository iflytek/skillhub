package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Purpose;
import com.iflytek.skillhub.service.SamlOriginalAccountProofService.Method;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class EnterpriseSamlAuthDtos {
    private EnterpriseSamlAuthDtos() {}

    public record SamlTrialRequest(@NotBlank @Size(max = 128) String revision, @Size(max = 2048) String returnTo) {}
    public record SamlPrepareRequest(@NotNull Method method,
            @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
            @Schema(accessMode = Schema.AccessMode.WRITE_ONLY, format = "password") @Size(max = 1024) String currentPassword) {
        @Override public String toString() { return "SamlPrepareRequest[" + method + "]"; }
    }
    public record SamlAuthorizationResponse(@NotNull String authorizationUrl) {
        @Override public String toString() { return "SamlAuthorizationResponse[redacted]"; }
    }
    public record SamlSelfLinkOption(@NotNull String connectionId, @NotNull String displayName,
                                     boolean passwordAvailable, boolean oidcAvailable) {}
    public record SamlConfirmationResponse(@NotNull Purpose purpose, @NotNull String organizationName,
            @NotNull String connectionName, @NotNull String subjectSummary, String currentUserId, String currentAccountName) {}
    public record SamlCompletionResponse(@NotNull String returnTo) {}
}
