package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record LdapRegistrationLookupRequest(
        @NotBlank @Size(max = 512) @Pattern(regexp = "[^\\p{Cntrl}]*") String username,
        @Size(min = 1, max = 64) String membershipId
) {
    @JsonAnySetter
    public void rejectUnknownField(String name, Object value) {
        throw new IllegalArgumentException("Unsupported LDAP registration field");
    }

    @Override
    public String toString() {
        return "LdapRegistrationLookupRequest";
    }
}
