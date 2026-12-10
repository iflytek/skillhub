package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public final class FeishuLoginConnectionRequest {
    private FeishuLoginConnectionRequest() {
    }

    @Schema(name = "FeishuLoginConnectionCreate")
    public record Create(@NotBlank @Size(max = 128) String displayName,
                         @NotNull @Valid Settings configuration) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) {
            throw unsupportedField();
        }
    }

    @Schema(name = "FeishuLoginConnectionRevision")
    public record Revision(@NotBlank @Size(max = 64) String expectedRevisionId,
                           @NotNull @Valid Settings configuration) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) {
            throw unsupportedField();
        }
    }

    @Schema(name = "FeishuLoginConnectionSettings")
    public record Settings(@NotBlank @Size(max = 64) String appId,
                           @Size(max = 20) List<@Size(max = 128) String> tenantKeys,
                           @Size(max = 512) String authorizeUri,
                           @Size(max = 512) String tokenUri,
                           @Size(max = 512) String userInfoUri) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) {
            throw unsupportedField();
        }
    }

    private static IllegalArgumentException unsupportedField() {
        return new IllegalArgumentException("Unsupported Feishu login connection configuration field");
    }
}
