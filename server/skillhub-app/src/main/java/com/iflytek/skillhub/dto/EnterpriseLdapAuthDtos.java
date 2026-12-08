package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class EnterpriseLdapAuthDtos {
    private EnterpriseLdapAuthDtos() {}

    public record LoginRequest(
            @NotBlank @Size(max = 512) String username,
            @NotEmpty @Size(max = 4096) @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
            @Schema(accessMode = Schema.AccessMode.WRITE_ONLY, format = "password") String password,
            @Size(max = 2048) String returnTo
    ) {
        @Override
        public String toString() {
            return "LoginRequest[redacted]";
        }
    }

    public record LoginResponse(String returnTo) {}

    public record PrepareLinkRequest(
            @NotBlank @Size(max = 512) String username,
            @NotEmpty @Size(max = 4096) @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
            @Schema(accessMode = Schema.AccessMode.WRITE_ONLY, format = "password") String password,
            @NotEmpty @Size(max = 1024) @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
            @Schema(accessMode = Schema.AccessMode.WRITE_ONLY, format = "password") String currentPassword
    ) {
        @Override
        public String toString() {
            return "PrepareLinkRequest[redacted]";
        }
    }

    public record LinkAttemptRequest(
            @NotBlank @Pattern(regexp = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}") String attempt
    ) {}
}
