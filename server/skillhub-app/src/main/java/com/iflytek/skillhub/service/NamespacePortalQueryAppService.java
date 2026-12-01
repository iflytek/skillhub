package com.iflytek.skillhub.service;

import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessPolicy;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberService;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.namespace.NamespaceService;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.namespace.NamespaceType;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.skill.conversion.SkillConversionItemStatus;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.dto.MemberResponse;
import com.iflytek.skillhub.dto.MyNamespaceResponse;
import com.iflytek.skillhub.dto.NamespaceResponse;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.dto.ownership.DepartedSkillResponse;
import com.iflytek.skillhub.dto.ownership.MemberRemovalImpactResponse;
import com.iflytek.skillhub.dto.ownership.SkillConversionProgressResponse;
import com.iflytek.skillhub.repository.SkillOwnershipQueryRepository;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Query-facing namespace application service that keeps controller methods
 * thin while preserving current response contracts.
 */
@Service
public class NamespacePortalQueryAppService {

    private final NamespaceRepository namespaceRepository;
    private final NamespaceService namespaceService;
    private final NamespaceMemberService namespaceMemberService;
    private final NamespaceAccessPolicy namespaceAccessPolicy;
    private final UserAccountRepository userAccountRepository;
    private final SkillOwnershipQueryRepository ownershipQueryRepository;

    public NamespacePortalQueryAppService(NamespaceRepository namespaceRepository,
                                          NamespaceService namespaceService,
                                          NamespaceMemberService namespaceMemberService,
                                          NamespaceAccessPolicy namespaceAccessPolicy,
                                          UserAccountRepository userAccountRepository,
                                          SkillOwnershipQueryRepository ownershipQueryRepository) {
        this.namespaceRepository = namespaceRepository;
        this.namespaceService = namespaceService;
        this.namespaceMemberService = namespaceMemberService;
        this.namespaceAccessPolicy = namespaceAccessPolicy;
        this.userAccountRepository = userAccountRepository;
        this.ownershipQueryRepository = ownershipQueryRepository;
    }

    @Transactional(readOnly = true)
    public PageResponse<NamespaceResponse> listNamespaces(Pageable pageable,
                                                          Map<Long, NamespaceRole> userNamespaceRoles,
                                                          Set<String> platformRoles) {
        if (isSuperAdmin(platformRoles)) {
            return PageResponse.from(namespaceRepository.findByStatus(NamespaceStatus.ACTIVE, pageable)
                    .map(NamespaceResponse::from));
        }

        Map<Long, NamespaceRole> namespaceRoles = userNamespaceRoles != null ? userNamespaceRoles : Map.of();
        if (namespaceRoles.isEmpty()) {
            Page<NamespaceResponse> empty = new PageImpl<>(
                    List.of(),
                    PageRequest.of(pageable.getPageNumber(), pageable.getPageSize()),
                    0
            );
            return PageResponse.from(empty);
        }

        List<Namespace> scopedNamespaces = namespaceRepository.findByIdIn(namespaceRoles.keySet().stream().toList()).stream()
                .filter(namespace -> namespace.getStatus() == NamespaceStatus.ACTIVE)
                .sorted(Comparator.comparing(Namespace::getSlug))
                .toList();
        int fromIndex = Math.min((int) pageable.getOffset(), scopedNamespaces.size());
        int toIndex = Math.min(fromIndex + pageable.getPageSize(), scopedNamespaces.size());
        Page<NamespaceResponse> page = new PageImpl<>(
                scopedNamespaces.subList(fromIndex, toIndex).stream()
                        .map(NamespaceResponse::from)
                        .toList(),
                pageable,
                scopedNamespaces.size()
        );
        return PageResponse.from(page);
    }

    @Transactional(readOnly = true)
    public List<MyNamespaceResponse> listMyNamespaces(Map<Long, NamespaceRole> userNamespaceRoles,
                                                      Set<String> platformRoles) {
        Map<Long, NamespaceRole> namespaceRoles = userNamespaceRoles != null ? userNamespaceRoles : Map.of();
        if (namespaceRoles.isEmpty()) {
            return List.of();
        }

        return namespaceRepository.findByIdIn(namespaceRoles.keySet().stream().toList()).stream()
                .sorted(Comparator.comparing(Namespace::getSlug))
                .map(namespace -> toMyNamespaceResponse(namespace, namespaceRoles.get(namespace.getId())))
                .toList();
    }

    @Transactional(readOnly = true)
    public PageResponse<MyNamespaceResponse> listMyNamespacesPage(Pageable pageable,
                                                                  Map<Long, NamespaceRole> userNamespaceRoles,
                                                                  Set<String> platformRoles) {
        Map<Long, NamespaceRole> namespaceRoles = userNamespaceRoles != null ? userNamespaceRoles : Map.of();
        if (namespaceRoles.isEmpty()) {
            Page<MyNamespaceResponse> empty = new PageImpl<>(List.of(), pageable, 0);
            return PageResponse.from(empty);
        }

        Pageable sortedPageable = pageable.isPaged()
                ? PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                        org.springframework.data.domain.Sort.by("slug").ascending())
                : PageRequest.of(0, 10, org.springframework.data.domain.Sort.by("slug").ascending());
        Page<MyNamespaceResponse> page = namespaceRepository
                .findByIdIn(namespaceRoles.keySet().stream().toList(), sortedPageable)
                .map(namespace -> toMyNamespaceResponse(namespace, namespaceRoles.get(namespace.getId())));
        return PageResponse.from(page);
    }

    @Transactional(readOnly = true)
    public NamespaceResponse getNamespace(String slug,
                                          String userId,
                                          Map<Long, NamespaceRole> userNamespaceRoles,
                                          Set<String> platformRoles) {
        if (isSuperAdmin(platformRoles)) {
            return NamespaceResponse.from(namespaceService.getNamespaceBySlug(slug));
        }

        Map<Long, NamespaceRole> namespaceRoles = userNamespaceRoles != null ? userNamespaceRoles : Map.of();
        Namespace namespace = namespaceService.getNamespaceBySlugForRead(
                slug,
                userId,
                namespaceRoles);
        if (!namespaceRoles.containsKey(namespace.getId())) {
            throw new DomainForbiddenException("error.namespace.membership.required");
        }
        return NamespaceResponse.from(namespace);
    }

    @Transactional(readOnly = true)
    public PageResponse<MemberResponse> listMembers(String slug, Pageable pageable, String userId, Set<String> platformRoles) {
        Namespace namespace = namespaceService.getNamespaceBySlug(slug);
        if (namespace.getType() != NamespaceType.TEAM) {
            Set<String> roles = platformRoles != null ? platformRoles : Set.of();
            if (!roles.contains("SUPER_ADMIN") && !roles.contains("USER_ADMIN")) {
                throw new DomainForbiddenException("error.namespace.global.members.platformAdmin.required");
            }
        } else {
            namespaceService.assertMember(namespace.getId(), userId);
        }
        Page<NamespaceMember> members = namespaceMemberService.listMembers(namespace.getId(), pageable);

        List<String> memberUserIds = members.getContent().stream()
                .map(NamespaceMember::getUserId)
                .toList();

        Map<String, UserAccount> userMap = memberUserIds.isEmpty()
                ? Map.of()
                : userAccountRepository.findByIdIn(memberUserIds).stream()
                        .collect(Collectors.toMap(UserAccount::getId, Function.identity()));

        return PageResponse.from(members.map(member ->
                MemberResponse.from(member, userMap.get(member.getUserId()))
        ));
    }

    /**
     * Historical Skills whose owner left the namespace (REQ-DEP-05). Nothing is converted here:
     * the list exists so an operator can decide explicitly.
     */
    @Transactional(readOnly = true)
    public PageResponse<DepartedSkillResponse> listDepartedOwnedSkills(String slug,
                                                                      String keyword,
                                                                      Pageable pageable,
                                                                      String userId,
                                                                      Set<String> platformRoles) {
        Namespace namespace = requireManageableNamespace(slug, userId, platformRoles);
        return PageResponse.from(ownershipQueryRepository
                .findDepartedOwnedSkills(namespace.getId(), keyword, pageable)
                .map(skill -> DepartedSkillResponse.from(skill, namespace.getSlug())));
    }

    /** Namespace-owned Skills nobody maintains (REQ-DEP-06). */
    @Transactional(readOnly = true)
    public PageResponse<DepartedSkillResponse> listSkillsWithoutMaintainer(String slug,
                                                                          String keyword,
                                                                          Pageable pageable,
                                                                          String userId,
                                                                          Set<String> platformRoles) {
        Namespace namespace = requireManageableNamespace(slug, userId, platformRoles);
        return PageResponse.from(ownershipQueryRepository
                .findSkillsWithoutMaintainer(namespace.getId(), keyword, pageable)
                .map(skill -> DepartedSkillResponse.from(skill, namespace.getSlug())));
    }

    /** Unfinished removal conversions in one namespace, with their item progress (REQ-DEP-09). */
    @Transactional(readOnly = true)
    public List<SkillConversionProgressResponse> listConversionProgress(String slug,
                                                                       int limit,
                                                                       String userId,
                                                                       Set<String> platformRoles) {
        Namespace namespace = requireManageableNamespace(slug, userId, platformRoles);
        return ownershipQueryRepository.findUnfinishedConversions(namespace.getId(), limit).stream()
                .map(conversion -> {
                    var items = ownershipQueryRepository.findConversionItems(conversion.getId());
                    long pending = items.stream()
                            .filter(item -> item.getStatus() == SkillConversionItemStatus.PENDING)
                            .count();
                    return SkillConversionProgressResponse.from(conversion, items, pending);
                })
                .toList();
    }

    /**
     * What removing one member would take away (REQ-DEP-06). The dialog shows the counts and the
     * immediate loss of internal access before the operator confirms.
     */
    @Transactional(readOnly = true)
    public MemberRemovalImpactResponse memberRemovalImpact(String slug,
                                                          String memberUserId,
                                                          String userId,
                                                          Set<String> platformRoles) {
        Namespace namespace = requireManageableNamespace(slug, userId, platformRoles);
        return new MemberRemovalImpactResponse(
                memberUserId,
                ownershipQueryRepository.countOwnedSkills(namespace.getId(), memberUserId),
                ownershipQueryRepository.countMaintainedSkills(namespace.getId(), memberUserId),
                true);
    }

    /** The namespace, after checking the caller may manage its members. */
    private Namespace requireManageableNamespace(String slug, String userId, Set<String> platformRoles) {
        Namespace namespace = namespaceService.getNamespaceBySlug(slug);
        if (isSuperAdmin(platformRoles)) {
            return namespace;
        }
        if (namespace.getType() != NamespaceType.TEAM) {
            throw new DomainForbiddenException("error.namespace.global.members.platformAdmin.required");
        }
        namespaceService.assertAdminOrOwner(namespace.getId(), userId);
        return namespace;
    }

    private MyNamespaceResponse toMyNamespaceResponse(Namespace namespace, NamespaceRole role) {
        return MyNamespaceResponse.from(
                namespace,
                role,
                namespaceAccessPolicy,
                role != null && namespaceService.canDelete(namespace, role));
    }

    private boolean isSuperAdmin(Set<String> platformRoles) {
        return platformRoles != null && platformRoles.contains("SUPER_ADMIN");
    }
}
