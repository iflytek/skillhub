package com.iflytek.skillhub.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CasRegistrationRequest(
        @NotBlank @Size(max = 64) String expectedRevisionId,
        @NotBlank @Size(max = 1024) String subject,
        @Size(max = 64) String membershipId,
        @Size(max = 128) String displayName
) {}
