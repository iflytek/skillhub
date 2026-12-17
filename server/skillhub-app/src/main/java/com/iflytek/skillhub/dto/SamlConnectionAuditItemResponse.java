package com.iflytek.skillhub.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * Safe, organization-scoped projection of a login connection audit event.
 * The audit detail JSON is intentionally not part of this response.
 */
@Schema(name = "SamlConnectionAuditItem")
public record SamlConnectionAuditItemResponse(
        Long id,
        String action,
        String category,
        String result,
        String revisionId,
        String requestId,
        String actorUserId,
        Instant timestamp
) {
}
