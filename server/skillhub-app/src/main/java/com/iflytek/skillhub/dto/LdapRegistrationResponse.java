package com.iflytek.skillhub.dto;

public record LdapRegistrationResponse(String id, String membershipId, Status status) {
    public enum Status { PENDING, CONSUMED, REVOKED }
}
