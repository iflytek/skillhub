package com.iflytek.skillhub.dto;

import jakarta.validation.constraints.NotNull;

public record MergeVerifyRequest(
    @NotNull(message = "{error.auth.merge.requestIdRequired}")
    Long mergeRequestId
) {}
