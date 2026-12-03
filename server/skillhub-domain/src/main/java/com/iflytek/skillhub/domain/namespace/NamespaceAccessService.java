package com.iflytek.skillhub.domain.namespace;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

/**
 * Resolves effective Namespace access as the highest role from manual membership and active
 * source-owned grants. Manual membership remains a separate persisted relation.
 */
@Service
public class NamespaceAccessService {

    private final NamespaceMemberRepository members;
    private final NamespaceAccessGrantRepository grants;

    public NamespaceAccessService(
            NamespaceMemberRepository members,
            NamespaceAccessGrantRepository grants
    ) {
        this.members = members;
        this.grants = grants;
    }

    public Optional<NamespaceRole> findRole(Long namespaceId, String userId) {
        Optional<NamespaceRole> manual = members
                .findByNamespaceIdAndUserId(namespaceId, userId)
                .map(NamespaceMember::getRole);
        Optional<NamespaceRole> source = grants.findActiveRoleGrant(namespaceId, userId);
        return highest(manual, source);
    }

    public Map<Long, NamespaceRole> rolesForUser(String userId) {
        Map<Long, NamespaceRole> roles = new HashMap<>();
        for (NamespaceMember member : members.findByUserId(userId)) {
            roles.merge(member.getNamespaceId(), member.getRole(), NamespaceAccessService::higher);
        }
        grants.findActiveRoleGrantsForUser(userId)
                .forEach((namespaceId, role) -> roles.merge(namespaceId, role, NamespaceAccessService::higher));
        return Map.copyOf(roles);
    }

    public Map<String, NamespaceRole> rolesForUsers(Long namespaceId, Collection<String> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Map<String, NamespaceRole> roles = new HashMap<>();
        members.findByNamespaceIdAndUserIdIn(namespaceId, userIds)
                .forEach(member -> roles.merge(member.getUserId(), member.getRole(), NamespaceAccessService::higher));
        grants.findActiveRoleGrantsForUsers(namespaceId, userIds)
                .forEach((userId, role) -> roles.merge(userId, role, NamespaceAccessService::higher));
        return Map.copyOf(roles);
    }

    public boolean isMember(Long namespaceId, String userId) {
        return members.findByNamespaceIdAndUserId(namespaceId, userId).isPresent()
                || grants.findActiveRoleGrant(namespaceId, userId).isPresent();
    }

    public boolean isAdminOrOwner(Long namespaceId, String userId) {
        NamespaceRole role = findRole(namespaceId, userId).orElse(null);
        return role == NamespaceRole.OWNER || role == NamespaceRole.ADMIN;
    }

    /** Paged eligible members: manual membership unioned with active source-owned grants. */
    public Page<EffectiveNamespaceMember> searchMembers(Long namespaceId,
                                                        String excludedUserId,
                                                        String keyword,
                                                        Pageable pageable) {
        return grants.searchMembers(namespaceId, excludedUserId, keyword, pageable);
    }

    public boolean hasConfiguredMapping(Long namespaceId) {
        return grants.hasConfiguredMappingForNamespace(namespaceId);
    }

    public List<String> usersWithRoleIn(Long namespaceId, Set<NamespaceRole> allowedRoles) {
        Map<String, NamespaceRole> roles = new HashMap<>();
        members.findByNamespaceIdAndRoleIn(namespaceId, allowedRoles)
                .forEach(member -> roles.merge(
                        member.getUserId(), member.getRole(), NamespaceAccessService::higher));
        grants.findActiveRoleGrantsForNamespace(namespaceId)
                .forEach((userId, role) -> roles.merge(userId, role, NamespaceAccessService::higher));
        return roles.entrySet().stream()
                .filter(entry -> allowedRoles.contains(entry.getValue()))
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
    }

    private static Optional<NamespaceRole> highest(
            Optional<NamespaceRole> left,
            Optional<NamespaceRole> right
    ) {
        if (left.isEmpty()) {
            return right;
        }
        if (right.isEmpty()) {
            return left;
        }
        return Optional.of(higher(left.get(), right.get()));
    }

    public static NamespaceRole higher(NamespaceRole left, NamespaceRole right) {
        return rank(left) <= rank(right) ? left : right;
    }

    private static int rank(NamespaceRole role) {
        return switch (role) {
            case OWNER -> 0;
            case ADMIN -> 1;
            case MEMBER -> 2;
        };
    }
}
