package com.iflytek.skillhub.domain.namespace;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/**
 * Read-only projection of source-owned Namespace grants used for effective authorization.
 *
 * <p>This port deliberately contains no mutation methods. Directory reconciliation owns the
 * lifecycle of these grants; ordinary Namespace membership CRUD remains in
 * {@link NamespaceMemberRepository}.
 */
public interface NamespaceAccessGrantRepository {

    Optional<NamespaceRole> findActiveRoleGrant(Long namespaceId, String userId);

    Map<Long, NamespaceRole> findActiveRoleGrantsForUser(String userId);

    Map<String, NamespaceRole> findActiveRoleGrantsForUsers(
            Long namespaceId, Collection<String> userIds);

    Map<String, NamespaceRole> findActiveRoleGrantsForNamespace(Long namespaceId);

    boolean hasConfiguredMappingForNamespace(Long namespaceId);

    /**
     * Eligible users of one Namespace, newest access model included: manual members plus active
     * source-owned grants, highest role per user, excluding one user and optionally filtering by
     * display-name keyword (REQ-DEP-01). System, inactive and merged accounts are left out.
     */
    Page<EffectiveNamespaceMember> searchMembers(Long namespaceId,
                                                 String excludedUserId,
                                                 String keyword,
                                                 Pageable pageable);
}
