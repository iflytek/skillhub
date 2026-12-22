package com.iflytek.skillhub.dto;

import java.time.Instant;
import java.util.List;

public record OrganizationLoginPolicyResponse(
        String organizationId,
        String state,
        boolean required,
        boolean eligible,
        String blockedReason,
        boolean canManage,
        boolean enterpriseSessionVerified,
        String suspendedReason,
        Instant suspendedAt,
        String updatedBy,
        Instant updatedAt,
        long version,
        long activeMemberCount,
        long unboundMemberCount,
        List<PolicyConnection> connections
) {
    public record PolicyConnection(
            String id,
            String displayName,
            String protocol,
            String status,
            String activeRevisionId,
            Long activeRevisionNumber,
            String activeProbeStatus,
            Instant activeRevisionLastSuccessfulLoginAt,
            Instant lastSuccessfulLoginAt
    ) {
    }
}
