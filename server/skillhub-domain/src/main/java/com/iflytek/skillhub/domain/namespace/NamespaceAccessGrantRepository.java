package com.iflytek.skillhub.domain.namespace;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;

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

    /**
     * Returns Namespace IDs with an ACTIVE source grant row even when the grant is not currently
     * effective because the account, Organization membership, or Organization is inactive.
     */
    java.util.List<Long> findActiveGrantedNamespaceIdsForUser(String userId);

    boolean hasConfiguredMappingForNamespace(Long namespaceId);
}
