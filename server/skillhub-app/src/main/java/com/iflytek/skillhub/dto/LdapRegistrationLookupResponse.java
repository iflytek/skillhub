package com.iflytek.skillhub.dto;

public record LdapRegistrationLookupResponse(String attempt, String loginName, String displayName) {
    @Override
    public String toString() {
        return "LdapRegistrationLookupResponse";
    }
}
