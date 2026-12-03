package com.iflytek.skillhub.domain.namespace;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/**
 * Paged query over the union of manual members and effective source grants.
 */
public interface NamespaceEffectiveMemberRepository {

    Page<NamespaceEffectiveMember> searchEligibleMembers(
            Long namespaceId,
            String excludedUserId,
            String keyword,
            Pageable pageable
    );
}
