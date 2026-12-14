package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class LdapLoginConnectionRequest {
    private LdapLoginConnectionRequest() {
    }

    public record Create(@NotBlank @Size(max = 128) String displayName,
                         @NotNull @Valid Settings configuration) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) {
            throw unsupportedField();
        }
    }

    public record Revision(@NotBlank @Size(max = 64) String expectedRevisionId,
                           @NotNull @Valid Settings configuration) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) {
            throw unsupportedField();
        }
    }

    public record LdapEmployeeCheckRequest(
            @NotBlank @Size(max = 512) @Pattern(regexp = "[^\\p{Cntrl}]*") String username) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) {
            throw unsupportedField();
        }

        @Override
        public String toString() {
            return "LdapEmployeeCheckRequest";
        }
    }

    public record Settings(@NotBlank @Size(max = 128) String authority,
                           @NotBlank @Size(max = 512) String url,
                           @NotNull LdapDirectoryType directoryType,
                           @NotBlank @Size(max = 512) String baseDn,
                           @Size(max = 64) String loginAttribute,
                           @NotBlank @Size(max = 512) String bindDn) {
        @JsonAnySetter
        public void rejectUnknownField(String name, Object value) {
            throw unsupportedField();
        }
    }

    private static IllegalArgumentException unsupportedField() {
        return new IllegalArgumentException("Unsupported LDAP login connection configuration field");
    }
}
