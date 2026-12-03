package com.iflytek.skillhub.support;

import com.iflytek.skillhub.domain.namespace.EffectiveNamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessGrantRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;

/** Builds effective-access services for tests that exercise only manual membership. */
public final class NamespaceAccessTestSupport {

    private static final NamespaceAccessGrantRepository NO_GRANTS =
            new NamespaceAccessGrantRepository() {
                @Override
                public Optional<NamespaceRole> findActiveRoleGrant(Long namespaceId, String userId) {
                    return Optional.empty();
                }

                @Override
                public Map<Long, NamespaceRole> findActiveRoleGrantsForUser(String userId) {
                    return Map.of();
                }

                @Override
                public Map<String, NamespaceRole> findActiveRoleGrantsForUsers(
                        Long namespaceId, Collection<String> userIds
                ) {
                    return Map.of();
                }

                @Override
                public Map<String, NamespaceRole> findActiveRoleGrantsForNamespace(Long namespaceId) {
                    return Map.of();
                }

                @Override
                public boolean hasConfiguredMappingForNamespace(Long namespaceId) {
                    return false;
                }

                @Override
                public org.springframework.data.domain.Page<EffectiveNamespaceMember> searchMembers(
                        Long namespaceId, String excludedUserId, String keyword,
                        org.springframework.data.domain.Pageable pageable
                ) {
                    return org.springframework.data.domain.Page.empty(pageable);
                }
            };

    private NamespaceAccessTestSupport() {
    }

    public static NamespaceAccessService manual(NamespaceMemberRepository members) {
        return new NamespaceAccessService(members, NO_GRANTS);
    }

    public static NamespaceAccessService of(
            NamespaceMemberRepository members,
            NamespaceAccessGrantRepository grants
    ) {
        return new NamespaceAccessService(members, grants);
    }
}
