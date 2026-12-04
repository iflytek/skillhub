package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record OidcPreauthorizationRequest(
        @NotBlank @Size(max = 64) String membershipId,
        @NotBlank @Size(max = 64) String loginConnectionId,
        @NotBlank @Size(max = 64) String expectedActiveRevisionId,
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) @NotBlank @Size(max = 1024) String subject
) {
    @JsonAnySetter
    public void rejectUnknownField(String name, Object value) {
        throw new IllegalArgumentException("Unsupported preauthorization field");
    }

    @Override
    public String toString() {
        return "OidcPreauthorizationRequest[subject=<redacted>]";
    }
}
