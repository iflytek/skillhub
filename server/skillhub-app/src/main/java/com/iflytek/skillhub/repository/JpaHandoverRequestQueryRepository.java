package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillStatus;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverKind;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRequest;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.dto.handover.HandoverRequestItemResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Builds the participant-facing view of handover requests without per-row queries: Skills,
 * namespaces, participants and active global copies are loaded in batches (REQ-HO-02).
 */
@Repository
public class JpaHandoverRequestQueryRepository implements HandoverRequestQueryRepository {

    private final SkillRepository skillRepository;
    private final NamespaceRepository namespaceRepository;
    private final NamespaceMemberRepository memberRepository;
    private final UserAccountRepository userAccountRepository;

    public JpaHandoverRequestQueryRepository(SkillRepository skillRepository,
                                             NamespaceRepository namespaceRepository,
                                             NamespaceMemberRepository memberRepository,
                                             UserAccountRepository userAccountRepository) {
        this.skillRepository = skillRepository;
        this.namespaceRepository = namespaceRepository;
        this.memberRepository = memberRepository;
        this.userAccountRepository = userAccountRepository;
    }

    @Override
    public Page<HandoverRequestItemResponse> toItems(Page<SkillHandoverRequest> requests, String viewerId) {
        if (requests.isEmpty()) {
            return new PageImpl<>(List.of(), requests.getPageable(), requests.getTotalElements());
        }
        List<SkillHandoverRequest> rows = requests.getContent();
        Map<Long, Skill> skills = skillRepository.findByIdIn(
                        rows.stream().map(SkillHandoverRequest::getSkillId).distinct().toList())
                .stream().collect(Collectors.toMap(Skill::getId, Function.identity()));
        Map<Long, Namespace> namespaces = namespaceRepository.findByIdIn(
                        rows.stream().map(SkillHandoverRequest::getNamespaceId).distinct().toList())
                .stream().collect(Collectors.toMap(Namespace::getId, Function.identity()));
        Map<String, UserAccount> users = userAccountRepository.findByIdIn(rows.stream()
                        .flatMap(request -> Stream.of(request.getInitiatedBy(), request.getToUserId()))
                        .distinct().toList())
                .stream().collect(Collectors.toMap(UserAccount::getId, Function.identity()));
        Map<Long, Skill> globalCopies = skillRepository.findBySourceSkillIdIn(
                        skills.values().stream().map(Skill::getId).toList())
                .stream()
                .filter(copy -> copy.getStatus() == SkillStatus.ACTIVE && !copy.isHidden())
                .collect(Collectors.toMap(Skill::getSourceSkillId, Function.identity(), (first, second) -> first));
        Map<Long, Namespace> copyNamespaces = globalCopies.isEmpty()
                ? Map.of()
                : namespaceRepository.findByIdIn(globalCopies.values().stream()
                        .map(Skill::getNamespaceId).distinct().toList())
                .stream().collect(Collectors.toMap(Namespace::getId, Function.identity()));

        Map<Long, NamespaceRole> viewerRoles = memberRepository.findByUserId(viewerId).stream()
                .collect(Collectors.toMap(NamespaceMember::getNamespaceId, NamespaceMember::getRole,
                        (first, second) -> first));

        Instant now = Instant.now();
        List<HandoverRequestItemResponse> items = rows.stream()
                .map(request -> toItem(request, viewerId, now, skills, namespaces, users, globalCopies,
                        copyNamespaces, viewerRoles))
                .toList();
        return new PageImpl<>(items, requests.getPageable(), requests.getTotalElements());
    }

    /**
     * One request for a viewer. Returns {@code null} unless the viewer takes part in it or governs
     * its namespace, so a Skill page never reveals someone else's pending handover.
     */
    @Override
    public HandoverRequestItemResponse toItem(SkillHandoverRequest request, String viewerId) {
        boolean participant = viewerId.equals(request.getInitiatedBy()) || viewerId.equals(request.getToUserId());
        if (!participant && !hasGovernanceRole(request.getNamespaceId(), viewerId)) {
            return null;
        }
        return toItems(new PageImpl<>(List.of(request)), viewerId).getContent().getFirst();
    }

    private HandoverRequestItemResponse toItem(SkillHandoverRequest request,
                                               String viewerId,
                                               Instant now,
                                               Map<Long, Skill> skills,
                                               Map<Long, Namespace> namespaces,
                                               Map<String, UserAccount> users,
                                               Map<Long, Skill> globalCopies,
                                               Map<Long, Namespace> copyNamespaces,
                                               Map<Long, NamespaceRole> viewerRoles) {
        Skill skill = skills.get(request.getSkillId());
        Namespace namespace = namespaces.get(request.getNamespaceId());
        UserAccount initiator = users.get(request.getInitiatedBy());
        UserAccount recipient = users.get(request.getToUserId());
        Skill copy = globalCopies.get(request.getSkillId());
        Namespace copyNamespace = copy == null ? null : copyNamespaces.get(copy.getNamespaceId());
        boolean pending = request.getStatus() == SkillHandoverStatus.PENDING
                && request.getExpiresAt().isAfter(now);
        boolean governance = request.getKind() != SkillHandoverKind.VOLUNTARY
                && isGovernance(viewerRoles.get(request.getNamespaceId()));
        return new HandoverRequestItemResponse(
                request.getId(),
                request.getSkillId(),
                skill == null ? null : skill.getDisplayName(),
                skill == null ? null : skill.getSlug(),
                namespace == null ? null : namespace.getSlug(),
                request.getKind(),
                request.getStatus(),
                request.getReason(),
                request.getInitiatedBy(),
                initiator == null ? request.getInitiatedBy() : initiator.getDisplayName(),
                request.getToUserId(),
                recipient == null ? request.getToUserId() : recipient.getDisplayName(),
                request.getExpiresAt(),
                request.getCreatedAt(),
                request.getDecidedAt(),
                skill == null || skill.getVisibility() == null ? null : skill.getVisibility().name(),
                skill == null || skill.getStatus() == null ? null : skill.getStatus().name(),
                skill != null && skill.isHidden(),
                copyNamespace == null ? null : copyNamespace.getSlug(),
                copy == null ? null : copy.getSlug(),
                pending && viewerId.equals(request.getToUserId()),
                pending && (viewerId.equals(request.getInitiatedBy()) || governance));
    }

    private boolean hasGovernanceRole(Long namespaceId, String userId) {
        return memberRepository.findByNamespaceIdAndUserId(namespaceId, userId)
                .map(member -> isGovernance(member.getRole()))
                .orElse(false);
    }

    private static boolean isGovernance(NamespaceRole role) {
        return role == NamespaceRole.OWNER || role == NamespaceRole.ADMIN;
    }
}
