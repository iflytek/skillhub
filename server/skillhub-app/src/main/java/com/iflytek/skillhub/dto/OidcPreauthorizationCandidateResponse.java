package com.iflytek.skillhub.dto;

public record OidcPreauthorizationCandidateResponse(
        String membershipId, String displayName, String userName, String claimId, String loginConnectionId,
        String loginConnectionName
) {}
