package com.iflytek.skillhub.domain.namespace;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Domain repository contract for namespace membership lookups and member administration.
 */
public interface NamespaceMemberRepository {
    Optional<NamespaceMember> findByNamespaceIdAndUserId(Long namespaceId, String userId);
    List<NamespaceMember> findByUserId(String userId);
    Page<NamespaceMember> findByNamespaceId(Long namespaceId, Pageable pageable);

    /**
     * Paged members of one namespace who may receive a handover: active, non-system accounts,
     * excluding the given user.
     */
    Page<NamespaceMember> searchEligibleMembers(Long namespaceId, String excludedUserId, Pageable pageable);

    /** Same as {@link #searchEligibleMembers} restricted to a display-name keyword. */
    Page<NamespaceMember> searchEligibleMembersByKeyword(Long namespaceId, String keyword,
                                                         String excludedUserId, Pageable pageable);
    List<NamespaceMember> findByNamespaceIdAndRoleIn(Long namespaceId, Collection<NamespaceRole> roles);
    List<NamespaceMember> findByNamespaceIdAndUserIdIn(Long namespaceId, Collection<String> userIds);
    NamespaceMember save(NamespaceMember member);
    void deleteByNamespaceId(Long namespaceId);
    void deleteByNamespaceIdAndUserId(Long namespaceId, String userId);
}
