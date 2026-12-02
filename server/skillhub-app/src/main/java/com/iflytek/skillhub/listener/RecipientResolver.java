package com.iflytek.skillhub.listener;

import com.iflytek.skillhub.auth.repository.UserRoleBindingRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import java.util.LinkedHashSet;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

@Component
public class RecipientResolver {

    private final NamespaceAccessService namespaceAccessService;
    private final UserRoleBindingRepository userRoleBindingRepository;

    public RecipientResolver(NamespaceAccessService namespaceAccessService,
                              UserRoleBindingRepository userRoleBindingRepository) {
        this.namespaceAccessService = namespaceAccessService;
        this.userRoleBindingRepository = userRoleBindingRepository;
    }

    public List<String> resolveNamespaceAdmins(Long namespaceId) {
        return namespaceAccessService.usersWithRoleIn(
                namespaceId, Set.of(NamespaceRole.OWNER, NamespaceRole.ADMIN));
    }

    public List<String> resolvePlatformSkillAdmins() {
        return userRoleBindingRepository.findByRole_CodeIn(Set.of("SKILL_ADMIN", "SUPER_ADMIN"))
                .stream()
                .map(binding -> binding.getUserId())
                .collect(java.util.stream.Collectors.collectingAndThen(
                        java.util.stream.Collectors.toCollection(LinkedHashSet::new),
                        List::copyOf
                ));
    }

    public List<String> resolvePlatformUserAdmins() {
        return userRoleBindingRepository.findByRole_CodeIn(Set.of("USER_ADMIN", "SUPER_ADMIN"))
                .stream()
                .map(binding -> binding.getUserId())
                .collect(java.util.stream.Collectors.collectingAndThen(
                        java.util.stream.Collectors.toCollection(LinkedHashSet::new),
                        List::copyOf
                ));
    }
}
