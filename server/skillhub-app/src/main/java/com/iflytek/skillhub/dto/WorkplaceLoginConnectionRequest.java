package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class WorkplaceLoginConnectionRequest {
    private WorkplaceLoginConnectionRequest() {}

    @Schema(name = "WorkplaceLoginConnectionCreate")
    public record Create(@NotBlank @Size(max = 128) String displayName, @NotNull @Valid Settings configuration) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) { throw unsupported(); }
    }

    @Schema(name = "WorkplaceLoginConnectionRevision")
    public record Revision(@NotBlank @Size(max = 64) String expectedRevisionId, @NotNull @Valid Settings configuration) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) { throw unsupported(); }
    }

    @Schema(name = "WorkplaceLoginConnectionSettings")
    public record Settings(@NotBlank @Size(max = 128) String corpId, @NotBlank @Size(max = 128) String appId) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) { throw unsupported(); }
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("Unsupported internal application setting");
    }
}
