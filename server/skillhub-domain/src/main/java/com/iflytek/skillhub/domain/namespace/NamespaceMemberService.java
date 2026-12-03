package com.iflytek.skillhub.domain.namespace;

import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.audit.AuditDetail;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.review.ReviewAutoPublicationHandoff;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionService;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverService;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.Optional;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Manages namespace membership additions, removals, and role changes under the
 * namespace governance rules.
 */
@Service
public class NamespaceMemberService {

    public static final String REASON_ROLE_CHANGED = "ROLE_CHANGED";
    public static final String REASON_MEMBER_REMOVED = "MEMBER_REMOVED";
    public static final String REASON_ACCOUNT_MERGED = "ACCOUNT_MERGED";
    public static final String REASON_ACCOUNT_INACTIVE = "ACCOUNT_INACTIVE";
    public static final String REASON_ORGANIZATION_MEMBERSHIP_INACTIVE =
            "ORGANIZATION_MEMBERSHIP_INACTIVE";
    public static final String REASON_SOURCE_ACCESS_REVOKED = "SOURCE_ACCESS_REVOKED";

    private final NamespaceMemberRepository namespaceMemberRepository;
    private final NamespaceAccessService namespaceAccessService;
    private final NamespaceAccessGrantRepository namespaceAccessGrants;
    private final NamespaceService namespaceService;
    private final NamespaceAccessPolicy namespaceAccessPolicy;
    private final NamespaceRepository namespaceRepository;
    private final UserAccountRepository userAccountRepository;
    private final AuditLogService auditLogService;
    private final ReviewAutoPublicationHandoff autoPublicationHandoff;
    private final SkillHandoverService handoverService;
    private final SkillOwnershipConversionService conversionService;

    public NamespaceMemberService(NamespaceMemberRepository namespaceMemberRepository,
                                  NamespaceAccessService namespaceAccessService,
                                  NamespaceAccessGrantRepository namespaceAccessGrants,
                                  NamespaceService namespaceService,
                                  NamespaceAccessPolicy namespaceAccessPolicy,
                                  NamespaceRepository namespaceRepository,
                                  UserAccountRepository userAccountRepository,
                                  AuditLogService auditLogService,
                                  ReviewAutoPublicationHandoff autoPublicationHandoff,
                                  SkillHandoverService handoverService,
                                  SkillOwnershipConversionService conversionService) {
        this.namespaceMemberRepository = namespaceMemberRepository;
        this.namespaceAccessService = namespaceAccessService;
        this.namespaceAccessGrants = namespaceAccessGrants;
        this.namespaceService = namespaceService;
        this.namespaceAccessPolicy = namespaceAccessPolicy;
        this.namespaceRepository = namespaceRepository;
        this.userAccountRepository = userAccountRepository;
        this.auditLogService = auditLogService;
        this.autoPublicationHandoff = autoPublicationHandoff;
        this.handoverService = handoverService;
        this.conversionService = conversionService;
    }

    @Transactional
    public NamespaceMember addMember(Long namespaceId, String userId, NamespaceRole role, String operatorUserId) {
        lockUserThenNamespace(userId, namespaceId);
        assertMemberMutationAllowed(namespaceId);
        namespaceService.assertAdminOrOwner(namespaceId, operatorUserId);

        if (role == NamespaceRole.OWNER) {
            throw new DomainBadRequestException("error.namespace.member.owner.assignDirect");
        }

        if (namespaceMemberRepository.findByNamespaceIdAndUserId(namespaceId, userId).isPresent()) {
            throw new DomainBadRequestException("error.namespace.member.alreadyExists");
        }

        if (userAccountRepository.findById(userId).filter(account -> account.isActive()).isEmpty()) {
            throw new DomainBadRequestException("error.namespace.member.user.notFound");
        }
        NamespaceMember member = namespaceMemberRepository.save(new NamespaceMember(namespaceId, userId, role));
        recordMembership(operatorUserId, member, null, role);
        return member;
    }

    /**
     * Grants or revokes team-only automatic publication for one ordinary member of an ACTIVE TEAM
     * namespace. Revocation irreversibly hands pending eligible work back to normal review.
     */
    @Transactional
    public NamespaceMember setTeamAutoPublication(Long namespaceId,
                                                  String userId,
                                                  boolean granted,
                                                  String operatorUserId) {
        lockUserThenNamespace(userId, namespaceId);
        assertMemberMutationAllowed(namespaceId);
        namespaceService.assertAdminOrOwner(namespaceId, operatorUserId);
        NamespaceMember member = namespaceMemberRepository.findByNamespaceIdAndUserId(namespaceId, userId)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.member.notFound"));
        if (granted && member.getRole() != NamespaceRole.MEMBER) {
            throw new DomainBadRequestException("error.namespace.member.teamAutoPublication.memberOnly");
        }
        UUID before = member.getTeamAutoPublicationGrantId();
        UUID after = granted ? member.grantTeamAutoPublication() : null;
        if (!granted) {
            member.revokeTeamAutoPublication();
        }
        if (Objects.equals(before, after)) {
            return member;
        }
        NamespaceMember saved = namespaceMemberRepository.save(member);
        int handedOff = granted ? 0 : autoPublicationHandoff.handOffMember(namespaceId, userId);
        recordGrantChange(operatorUserId, saved, granted ? "GRANT" : "REVOKE", before, after, handedOff);
        return saved;
    }

    @Transactional
    public void removeMember(Long namespaceId, String userId, String operatorUserId) {
        lockUserThenNamespace(userId, namespaceId);
        assertMemberMutationAllowed(namespaceId);
        namespaceService.assertAdminOrOwner(namespaceId, operatorUserId);

        NamespaceMember member = namespaceMemberRepository.findByNamespaceIdAndUserId(namespaceId, userId)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.member.notFound"));

        if (member.getRole() == NamespaceRole.OWNER) {
            throw new DomainBadRequestException("error.namespace.member.owner.remove");
        }

        revokeForEligibilityLoss(member, operatorUserId, REASON_MEMBER_REMOVED);
        namespaceMemberRepository.deleteByNamespaceIdAndUserId(namespaceId, userId);
        recordMembership(operatorUserId, member, member.getRole(), null);
        recordRemovalIfAccessIsLost(namespaceId, userId, operatorUserId, REASON_MEMBER_REMOVED);
    }

    /**
     * Records the downstream responsibility transition only when this Namespace no longer has any
     * effective access for the user. Manual membership and source-owned grants are independent;
     * callers that remove either authority must invoke this while holding the Namespace row lock.
     */
    @Transactional
    public void recordRemovalIfAccessIsLost(
            Long namespaceId,
            String userId,
            String operatorUserId,
            String reason
    ) {
        if (namespaceAccessService.isMember(namespaceId, userId)) {
            return;
        }
        handoverService.invalidateForMembershipLoss(namespaceId, userId, reason);
        // REQ-DEP-02/REQ-DEP-08: record what this loss takes away in the same transaction; the
        // conversion itself runs afterwards in bounded batches, so removal never waits for it.
        conversionService.registerRemoval(namespaceId, userId, operatorUserId, reason);
    }

    /**
     * Re-evaluates every Namespace with an ACTIVE source grant after an account or Organization
     * membership transition made that grant ineffective. Namespace rows are locked in stable ID
     * order before the effective-access check so this composes with grant and membership changes.
     */
    @Transactional(readOnly = true)
    public List<Long> findEffectiveSourceGrantedNamespaceIds(String userId) {
        if (userId == null || userId.isBlank()) {
            return List.of();
        }
        return namespaceAccessGrants.findEffectiveGrantedNamespaceIdsForUser(userId);
    }

    /**
     * Locks the account before a lifecycle transition snapshots the Namespaces whose source grants
     * will stop being effective. Callers then change the lifecycle state and record the loss under
     * the same user lock, so concurrent transitions cannot register the same loss twice.
     */
    @Transactional
    public List<Long> lockUserThenFindEffectiveSourceGrantedNamespaceIds(String userId) {
        if (userId == null || userId.isBlank()) {
            return List.of();
        }
        userAccountRepository.findLockedById(userId);
        return namespaceAccessGrants.findEffectiveGrantedNamespaceIdsForUser(userId);
    }

    @Transactional
    public void recordSourceAccessLossForUser(
            String userId,
            List<Long> namespaceIds,
            String operatorUserId,
            String reason
    ) {
        if (userId == null || userId.isBlank() || namespaceIds == null || namespaceIds.isEmpty()) {
            return;
        }
        // REQ-DEP-09 lock contract: user first, then Namespace rows in stable ID order.
        userAccountRepository.findLockedById(userId);
        for (Long namespaceId : new TreeSet<>(namespaceIds)) {
            if (namespaceRepository.findLockedById(namespaceId).isEmpty()) {
                continue;
            }
            recordRemovalIfAccessIsLost(namespaceId, userId, operatorUserId, reason);
        }
    }

    @Transactional
    public NamespaceMember updateMemberRole(Long namespaceId, String userId, NamespaceRole newRole, String operatorUserId) {
        lockUserThenNamespace(userId, namespaceId);
        assertMemberMutationAllowed(namespaceId);
        namespaceService.assertAdminOrOwner(namespaceId, operatorUserId);

        if (newRole == NamespaceRole.OWNER) {
            throw new DomainBadRequestException("error.namespace.member.owner.setDirect");
        }

        NamespaceMember member = namespaceMemberRepository.findByNamespaceIdAndUserId(namespaceId, userId)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.member.notFound"));

        NamespaceRole before = member.getRole();
        if (before == NamespaceRole.OWNER) {
            throw new DomainBadRequestException("error.namespace.member.owner.setDirect");
        }
        if (newRole != NamespaceRole.MEMBER) {
            revokeForEligibilityLoss(member, operatorUserId, REASON_ROLE_CHANGED);
        }
        member.setRole(newRole);
        NamespaceMember saved = namespaceMemberRepository.save(member);
        if (before != newRole) recordMembership(operatorUserId, member, before, newRole);
        return saved;
    }

    @Transactional
    public void transferOwnership(Long namespaceId, String currentOwnerId, String newOwnerId) {
        if (currentOwnerId.compareTo(newOwnerId) <= 0) {
            userAccountRepository.findLockedById(currentOwnerId);
            userAccountRepository.findLockedById(newOwnerId);
        } else {
            userAccountRepository.findLockedById(newOwnerId);
            userAccountRepository.findLockedById(currentOwnerId);
        }
        namespaceRepository.findLockedById(namespaceId);
        Namespace namespace = namespaceService.getNamespace(namespaceId);
        if (!namespaceAccessPolicy.canTransferOwnership(namespace)) {
            throw new DomainBadRequestException("error.namespace.readonly", namespace.getSlug());
        }

        NamespaceMember currentOwner = namespaceMemberRepository.findByNamespaceIdAndUserId(namespaceId, currentOwnerId)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.owner.current.notFound"));

        if (currentOwner.getRole() != NamespaceRole.OWNER) {
            throw new DomainBadRequestException("error.namespace.owner.current.invalid");
        }

        NamespaceMember newOwner = namespaceMemberRepository.findByNamespaceIdAndUserId(namespaceId, newOwnerId)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.owner.new.notFound"));

        revokeForEligibilityLoss(newOwner, currentOwnerId, REASON_ROLE_CHANGED);
        currentOwner.setRole(NamespaceRole.ADMIN);
        newOwner.setRole(NamespaceRole.OWNER);

        namespaceMemberRepository.save(currentOwner);
        namespaceMemberRepository.save(newOwner);
    }

    public Optional<NamespaceRole> getMemberRole(Long namespaceId, String userId) {
        return namespaceMemberRepository.findByNamespaceIdAndUserId(namespaceId, userId)
                .map(NamespaceMember::getRole);
    }

    public Page<NamespaceMember> listMembers(Long namespaceId, Pageable pageable) {
        return namespaceMemberRepository.findByNamespaceId(namespaceId, pageable);
    }

    /**
     * Revokes team-only automatic publication because the member is leaving the {@code MEMBER} role,
     * being removed or being merged away: clears the grant identity, irreversibly hands the member's
     * pending eligible tasks to normal review (one notification each) and audits the actual operator
     * with the before value. A member without a grant is left untouched and not audited.
     *
     * <p>Every path that changes a member's role or deletes a membership outside this service must
     * call this first. The caller must hold the member's user lock and then the namespace row lock,
     * the same order this service uses, so revocation serializes with automatic approval.
     */
    public void revokeForEligibilityLoss(NamespaceMember member, String operatorUserId, String reason) {
        UUID before = member.revokeTeamAutoPublication();
        if (before == null) {
            return;
        }
        namespaceMemberRepository.save(member);
        int handedOff = autoPublicationHandoff.handOffMember(member.getNamespaceId(), member.getUserId());
        recordGrantChange(operatorUserId, member, reason, before, null, handedOff);
    }

    private void recordGrantChange(String operatorUserId,
                                   NamespaceMember member,
                                   String reason,
                                   UUID before,
                                   UUID after,
                                   int handedOffTasks) {
        auditLogService.record(operatorUserId, "TEAM_AUTO_PUBLICATION_CHANGE", "NAMESPACE_MEMBER", member.getId(),
                null, null, null, AuditDetail.builder()
                        .put("namespaceId", member.getNamespaceId())
                        .put("userId", member.getUserId())
                        .put("reason", reason)
                        .put("granted", after != null)
                        .put("beforeGrantId", before == null ? null : before.toString())
                        .put("afterGrantId", after == null ? null : after.toString())
                        .put("handedOffTasks", handedOffTasks)
                        .build());
    }

    private void recordMembership(String actor, NamespaceMember member, NamespaceRole before, NamespaceRole after) {
        auditLogService.record(actor, "NAMESPACE_MEMBERSHIP_CHANGE", "NAMESPACE_MEMBER", member.getId(),
                null, null, null, AuditDetail.builder().put("namespaceId", member.getNamespaceId())
                        .put("userId", member.getUserId()).put("before", before).put("after", after).build());
    }

    private void assertMemberMutationAllowed(Long namespaceId) {
        Namespace namespace = namespaceService.getNamespace(namespaceId);
        if (!namespaceAccessPolicy.canManageMembers(namespace)) {
            if (namespaceAccessPolicy.isImmutable(namespace)) {
                throw new DomainBadRequestException("error.namespace.system.immutable", namespace.getSlug());
            }
            throw new DomainBadRequestException("error.namespace.readonly", namespace.getSlug());
        }
    }

    private void lockUserThenNamespace(String userId, Long namespaceId) {
        userAccountRepository.findLockedById(userId);
        namespaceRepository.findLockedById(namespaceId);
    }
}
