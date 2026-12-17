package com.iflytek.skillhub.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Current per-repository auto-publication trust state for the platform {@code @github} source. */
@Schema(name = "GithubSyncTrustResponse")
public record GithubSyncTrustResponse(
        long sourceId,
        boolean trusted,
        UUID grantId,
        String trustedBy,
        Instant trustedAt,
        String trustReason,
        Map<String, Object> policy
) {}
