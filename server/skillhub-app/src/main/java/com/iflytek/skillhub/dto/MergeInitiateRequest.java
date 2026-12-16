package com.iflytek.skillhub.dto;

import jakarta.validation.constraints.NotBlank;

public record MergeInitiateRequest(
    @NotBlank(message = "{error.auth.merge.identifierRequired}")
    String secondaryIdentifier
) {}
