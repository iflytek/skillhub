package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record OrganizationOidcLinkStartRequest(
        @NotBlank @Size(max = 128) String publicHandle,
        @NotBlank @Size(max = 1024)
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
        @Schema(accessMode = Schema.AccessMode.WRITE_ONLY, format = "password")
        String password
) {
    @Override
    public String toString() {
        return "OrganizationOidcLinkStartRequest[REDACTED]";
    }
}
