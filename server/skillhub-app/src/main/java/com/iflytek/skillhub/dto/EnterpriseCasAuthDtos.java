package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

public final class EnterpriseCasAuthDtos {
    private EnterpriseCasAuthDtos() {}

    public record PrepareCasSelfLinkRequest(
            @NotEmpty @Size(max = 1024) @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
            @Schema(accessMode = Schema.AccessMode.WRITE_ONLY, format = "password") String currentPassword
    ) {
        @Override
        public String toString() {
            return "PrepareCasSelfLinkRequest[redacted]";
        }
    }

    public record PrepareCasSelfLinkResponse(String authorizationUrl) {
        @Override
        public String toString() {
            return "PrepareCasSelfLinkResponse[redacted]";
        }
    }
}
