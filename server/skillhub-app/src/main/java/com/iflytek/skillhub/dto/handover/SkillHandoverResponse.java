package com.iflytek.skillhub.dto.handover;

import com.iflytek.skillhub.domain.skill.handover.SkillHandoverKind;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRequest;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRecipient;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus;

import java.time.Instant;

public record SkillHandoverResponse(
        Long id,
        Long skillId,
        Long namespaceId,
        SkillHandoverKind kind,
        String toUserId,
        String initiatedBy,
        String reason,
        SkillHandoverStatus status,
        Instant expiresAt,
        Instant decidedAt,
        Instant createdAt) {

    public static SkillHandoverResponse from(SkillHandoverRequest request) {
        return new SkillHandoverResponse(
                request.getId(),
                request.getSkillId(),
                request.getNamespaceId(),
                request.getKind(),
                request.getToUserId(),
                request.getInitiatedBy(),
                request.getReason(),
                request.getStatus(),
                request.getExpiresAt(),
                request.getDecidedAt(),
                request.getCreatedAt());
    }

    public record Recipient(
            String userId,
            String displayName,
            String avatarUrl,
            NamespaceRole role) {

        public static Recipient from(SkillHandoverRecipient recipient) {
            return new Recipient(recipient.userId(), recipient.displayName(),
                    recipient.avatarUrl(), recipient.role());
        }
    }
}
