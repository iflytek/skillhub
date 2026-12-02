package com.iflytek.skillhub.domain.skill.handover;

import com.iflytek.skillhub.domain.namespace.NamespaceRole;

/** An eligible handover recipient shown to the initiator (REQ-HO-02). */
public record SkillHandoverRecipient(
        String userId,
        String displayName,
        String avatarUrl,
        NamespaceRole role) {
}
