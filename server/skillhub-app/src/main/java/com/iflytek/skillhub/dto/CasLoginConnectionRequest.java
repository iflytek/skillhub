package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.iflytek.skillhub.auth.connection.cas.CasConnectionConfiguration.Version;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class CasLoginConnectionRequest {
    private CasLoginConnectionRequest() {
    }

    @Schema(name = "CasLoginConnectionCreate")
    public record Create(@NotBlank @Size(max = 128) String displayName,
                         @NotNull @Valid Settings configuration) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) {
            throw unsupportedField();
        }
    }

    @Schema(name = "CasLoginConnectionRevision")
    public record Revision(@NotBlank @Size(max = 64) String expectedRevisionId,
                           @NotNull @Valid Settings configuration) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) {
            throw unsupportedField();
        }
    }

    @Schema(name = "CasLoginConnectionSettings")
    public record Settings(@NotBlank @Size(max = 128) String authority,
                           @NotBlank @Size(max = 512) String serverUrl,
                           @NotNull Version version,
                           @Size(max = 128) String subjectAttribute) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) {
            throw unsupportedField();
        }
    }

    private static IllegalArgumentException unsupportedField() {
        return new IllegalArgumentException("Unsupported CAS login connection configuration field");
    }
}
