package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class DingTalkLoginConnectionRequest {
    private DingTalkLoginConnectionRequest() {
    }

    @Schema(name = "DingTalkLoginConnectionCreate")
    public record Create(@NotBlank @Size(max = 128) String displayName,
                         @NotNull @Valid Settings configuration) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) {
            throw unsupportedField();
        }
    }

    @Schema(name = "DingTalkLoginConnectionRevision")
    public record Revision(@NotBlank @Size(max = 64) String expectedRevisionId,
                           @NotNull @Valid Settings configuration) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) {
            throw unsupportedField();
        }
    }

    @Schema(name = "DingTalkLoginConnectionSettings")
    public record Settings(@NotBlank @Size(max = 64) String appKey,
                           @Size(max = 512) String authorizeUri,
                           @Size(max = 512) String tokenUri,
                           @Size(max = 512) String userInfoUri,
                           @Size(max = 512) String corpTokenUri,
                           @Size(max = 512) String corpMemberUri) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) {
            throw unsupportedField();
        }
    }

    private static IllegalArgumentException unsupportedField() {
        return new IllegalArgumentException("Unsupported DingTalk login connection configuration field");
    }
}
