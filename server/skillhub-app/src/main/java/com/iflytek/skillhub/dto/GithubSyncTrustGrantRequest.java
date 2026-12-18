package com.iflytek.skillhub.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Grants or revokes per-repository auto-publication trust for the platform GitHub sync source.
 */
@Schema(name = "GithubSyncTrustGrantRequest")
public record GithubSyncTrustGrantRequest(
        @NotNull(message = "{validation.githubSync.trust.granted.notNull}")
        @Schema(description = "true to grant trust, false to revoke it")
        Boolean granted,
        @Size(max = 2000, message = "{validation.githubSync.trust.reason}")
        @Schema(description = "Administrator rationale; required and persisted when granting")
        String reason
) {}
