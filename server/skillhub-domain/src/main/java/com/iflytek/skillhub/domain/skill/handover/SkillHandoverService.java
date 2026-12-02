package com.iflytek.skillhub.domain.skill.handover;

import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.audit.AuditDetail;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.event.SkillHandoverDecidedEvent;
import com.iflytek.skillhub.domain.event.SkillHandoverRequestedEvent;
import com.iflytek.skillhub.domain.review.ReviewAutoPublicationHandoff;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillOwnershipType;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillStatus;
import com.iflytek.skillhub.domain.skill.service.SkillResponsibilityResolver;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Starts and completes Skill handovers (REQ-HO-01 to REQ-HO-06, REQ-HO-09).
 *
 * <p>Completion re-checks every condition while holding the user, namespace, request and Skill
 * locks in that order. Conversion keeps the Skill's identity, content and history; only ownership
 * and responsibility change. Notifications and audit entries are added by the delivery task that
 * owns them.
 */
@Service
public class SkillHandoverService {

    static final Duration DEFAULT_EXPIRY = Duration.ofDays(14);

    private final SkillRepository skillRepository;
    private final SkillHandoverRequestRepository requestRepository;
    private final NamespaceRepository namespaceRepository;
    private final NamespaceMemberRepository memberRepository;
    private final UserAccountRepository userAccountRepository;
    private final SkillResponsibilityResolver responsibilityResolver;
    private final AuditLogService auditLogService;
    private final ApplicationEventPublisher eventPublisher;
    private final ReviewAutoPublicationHandoff autoPublicationHandoff;
    private final Clock clock;

    public SkillHandoverService(SkillRepository skillRepository,
                                SkillHandoverRequestRepository requestRepository,
                                NamespaceRepository namespaceRepository,
                                NamespaceMemberRepository memberRepository,
                                UserAccountRepository userAccountRepository,
                                SkillResponsibilityResolver responsibilityResolver,
                                AuditLogService auditLogService,
                                ApplicationEventPublisher eventPublisher,
                                ReviewAutoPublicationHandoff autoPublicationHandoff,
                                Clock clock) {
        this.skillRepository = skillRepository;
        this.requestRepository = requestRepository;
        this.namespaceRepository = namespaceRepository;
        this.memberRepository = memberRepository;
        this.userAccountRepository = userAccountRepository;
        this.responsibilityResolver = responsibilityResolver;
        this.auditLogService = auditLogService;
        this.eventPublisher = eventPublisher;
        this.autoPublicationHandoff = autoPublicationHandoff;
        this.clock = clock;
    }

    @Transactional
    public SkillHandoverRequest start(Long skillId,
                                      SkillHandoverKind kind,
                                      String toUserId,
                                      String initiatorId,
                                      String reason) {
        if (kind == null || toUserId == null || initiatorId == null) {
            throw new DomainBadRequestException("error.skill.handover.request.invalid");
        }
        lockUsers(List.of(initiatorId, toUserId));

        Skill skill = skillRepository.findById(skillId)
                .orElseThrow(() -> new DomainBadRequestException("error.skill.notFound", skillId));
        Namespace namespace = lockActiveNamespace(skill.getNamespaceId());

        assertHandoverAllowed(skill);
        requireRecipient(namespace.getId(), toUserId);
        String responsible = responsibilityResolver.responsibleUser(skill)
                .orElseThrow(() -> new DomainForbiddenException("error.skill.handover.noResponsible", skill.getSlug()));
        if (toUserId.equals(responsible)) {
            throw new DomainBadRequestException("error.skill.handover.recipient.isResponsible");
        }
        requireReason(kind, reason);
        assertInitiatorCondition(skill, namespace.getId(), kind, initiatorId);
        assertNoSameSlugConflict(skill, toUserId);
        if (requestRepository.findPendingBySkillId(skillId).isPresent()) {
            throw new DomainConflictException("error.skill.handover.pendingExists", skill.getSlug());
        }

        Instant now = Instant.now(clock);
        SkillHandoverRequest request = SkillHandoverRequest.start(
                skill.getId(), namespace.getId(), kind, skill.getOwnershipType(),
                skill.getOwnerId(), skill.getMaintainerId(), skill.getOwnershipRevision(),
                toUserId, initiatorId, reason, now, now.plus(DEFAULT_EXPIRY));

        SkillHandoverRequest saved = requestRepository.save(request);
        audit(initiatorId, "SKILL_HANDOVER_REQUESTED", saved, skill, null);
        eventPublisher.publishEvent(new SkillHandoverRequestedEvent(saved.getId(), saved.getSkillId(),
                saved.getNamespaceId(), saved.getKind(), initiatorId, toUserId, now));

        // A recovery/governance request that assigns the Skill to the initiator replaces
        // acceptance with one explicit confirmation (REQ-HO-01).
        if (kind != SkillHandoverKind.VOLUNTARY && toUserId.equals(initiatorId)) {
            Skill locked = lockSkill(skill.getId());
            assertCompletionStillValid(locked, request, namespace, now);
            String previousResponsible = responsibilityResolver.responsibleUser(locked).orElse(null);
            Snapshot before = Snapshot.of(locked);
            convert(locked, toUserId);
            skillRepository.save(locked);
            autoPublicationHandoff.handOffSkill(locked.getId());
            saved.accept(initiatorId, now);
            saved = requestRepository.save(saved);
            audit(initiatorId, "SKILL_HANDOVER_ACCEPTED", saved, locked, null);
            auditConversion(initiatorId, saved, before, locked);
            publishDecided(saved, previousResponsible, now);
        }
        return saved;
    }

    @Transactional(noRollbackFor = DomainConflictException.class)
    public SkillHandoverRequest accept(Long requestId, String recipientId) {
        SkillHandoverRouting routing = requestRepository.findRoutingById(requestId)
                .orElseThrow(() -> new DomainBadRequestException("error.skill.handover.request.notFound", requestId));
        lockUsers(java.util.Arrays.asList(recipientId, routing.fromOwnerId(), routing.fromMaintainerId()));
        Namespace namespace = lockActiveNamespace(routing.namespaceId());
        SkillHandoverRequest request = lockRequest(requestId);
        Skill skill = lockSkill(request.getSkillId());
        Instant now = Instant.now(clock);

        if (!recipientId.equals(request.getToUserId())) {
            throw new DomainForbiddenException("error.skill.handover.recipient.notYou");
        }
        assertCompletionStillValid(skill, request, namespace, now);
        String previousResponsible = responsibilityResolver.responsibleUser(skill).orElse(null);
        Snapshot before = Snapshot.of(skill);
        convert(skill, recipientId);
        skillRepository.save(skill);
        autoPublicationHandoff.handOffSkill(skill.getId());
        request.accept(recipientId, now);
        SkillHandoverRequest saved = requestRepository.save(request);
        audit(recipientId, "SKILL_HANDOVER_ACCEPTED", saved, skill, null);
        auditConversion(recipientId, saved, before, skill);
        publishDecided(saved, previousResponsible, now);
        return saved;
    }

    @Transactional(noRollbackFor = DomainConflictException.class)
    public SkillHandoverRequest reject(Long requestId, String recipientId, String note) {
        lockUsers(List.of(recipientId));
        SkillHandoverRequest request = lockRequest(requestId);
        if (!recipientId.equals(request.getToUserId())) {
            throw new DomainForbiddenException("error.skill.handover.recipient.notYou");
        }
        Instant now = Instant.now(clock);
        try {
            request.reject(recipientId, note, now);
        } catch (DomainConflictException ex) {
            auditExpiryIfNeeded(request, now);
            throw ex;
        }
        SkillHandoverRequest saved = requestRepository.save(request);
        audit(recipientId, "SKILL_HANDOVER_REJECTED", saved, null, note);
        publishDecided(saved, null, now);
        return saved;
    }

    @Transactional(noRollbackFor = DomainConflictException.class)
    public SkillHandoverRequest cancel(Long requestId, String actorId) {
        lockUsers(List.of(actorId));
        SkillHandoverRequest request = lockRequest(requestId);
        boolean initiator = actorId.equals(request.getInitiatedBy());
        boolean namespaceOwner = request.getKind() != SkillHandoverKind.VOLUNTARY
                && hasRole(request.getNamespaceId(), actorId, NamespaceRole.OWNER);
        if (!initiator && !namespaceOwner) {
            throw new DomainForbiddenException("error.skill.handover.cancel.denied");
        }
        Instant now = Instant.now(clock);
        try {
            request.cancel(actorId, now);
        } catch (DomainConflictException ex) {
            auditExpiryIfNeeded(request, now);
            throw ex;
        }
        SkillHandoverRequest saved = requestRepository.save(request);
        audit(actorId, "SKILL_HANDOVER_CANCELLED", saved, null, null);
        publishDecided(saved, null, now);
        return saved;
    }

    private void assertCompletionStillValid(Skill skill,
                                            SkillHandoverRequest request,
                                            Namespace namespace,
                                            Instant now) {
        if (request.isExpired(now)) {
            request.expire(now);
            requestRepository.save(request);
            audit(null, "SKILL_HANDOVER_EXPIRED", request, skill, null);
            publishDecided(request, null, now);
            throw new DomainConflictException("error.skill.handover.expired");
        }
        if (!request.isPending()) {
            throw new DomainConflictException("error.skill.handover.notPending");
        }
        boolean sameOwnership = skill.getOwnershipType() == request.getFromOwnershipType()
                && equalsNullable(skill.getOwnerId(), request.getFromOwnerId())
                && equalsNullable(skill.getMaintainerId(), request.getFromMaintainerId())
                && skill.getOwnershipRevision() == request.getFromOwnershipRevision();
        if (!sameOwnership) {
            invalidate(request, "error.skill.handover.stale", now);
            throw new DomainConflictException("error.skill.handover.stale");
        }
        String responsible = responsibilityResolver.responsibleUser(skill).orElse(null);
        if (request.getToUserId().equals(responsible)) {
            invalidate(request, "error.skill.handover.recipient.isResponsible", now);
            throw new DomainConflictException("error.skill.handover.recipient.isResponsible");
        }
        requireRecipient(namespace.getId(), request.getToUserId());
        assertNoSameSlugConflict(skill, request.getToUserId());
        try {
            assertInitiatorCondition(skill, namespace.getId(), request.getKind(), request.getInitiatedBy());
        } catch (DomainBadRequestException | DomainForbiddenException ex) {
            invalidate(request, "error.skill.handover.initiator.invalid", now);
            throw new DomainConflictException("error.skill.handover.initiator.invalid");
        } catch (DomainConflictException ex) {
            // The initiating condition no longer holds: a recovery request whose original owner
            // rejoined can never complete. Retire it instead of leaving it PENDING, where it would
            // keep blocking new requests for this Skill through uk_skill_handover_pending.
            invalidate(request, ex.messageCode(), now);
            throw ex;
        }
    }

    private void invalidate(SkillHandoverRequest request, String note, Instant now) {
        request.invalidate(note, now);
        requestRepository.save(request);
        audit(null, "SKILL_HANDOVER_INVALIDATED", request, null, note);
        publishDecided(request, null, now);
    }

    private void convert(Skill skill, String recipientId) {
        if (skill.isNamespaceOwned()) {
            skill.assignMaintainer(recipientId);
        } else {
            skill.convertToNamespaceOwned(recipientId);
        }
    }

    /**
     * REQ-ADDR-04: a handover that would leave the recipient or the former owner with same-slug
     * records stays refused until exact addressing is validated for that case. Completion turns a
     * user-owned Skill into a namespace-owned one, whose record has no owner, so it can only coexist
     * with a personal record of the same slug by relying on slug-only resolution to choose one.
     */
    private void assertNoSameSlugConflict(Skill skill, String recipientId) {
        List<Skill> sameSlug = skillRepository.findByNamespaceIdAndSlug(skill.getNamespaceId(), skill.getSlug())
                .stream()
                .filter(other -> !other.getId().equals(skill.getId()))
                .filter(other -> other.getStatus() == SkillStatus.ACTIVE)
                .toList();
        if (sameSlug.isEmpty()) {
            return;
        }
        boolean recipientHasOne = sameSlug.stream()
                .anyMatch(other -> recipientId.equals(other.getOwnerId()));
        String formerResponsible = skill.isNamespaceOwned() ? skill.getMaintainerId() : skill.getOwnerId();
        boolean formerHasAnother = sameSlug.stream()
                .anyMatch(other -> formerResponsible != null && formerResponsible.equals(other.getOwnerId()));
        if (recipientHasOne || formerHasAnother) {
            throw new DomainConflictException("error.skill.handover.sameSlugConflict", skill.getSlug());
        }
    }

    private void assertHandoverAllowed(Skill skill) {
        if (skill.isGithubSyncManaged()) {
            throw new DomainForbiddenException("error.skill.handover.githubSyncManaged");
        }
        if (skill.getSourceSkillId() != null) {
            throw new DomainForbiddenException("error.skill.handover.globalCopy");
        }
        responsibilityResolver.responsibleUser(skill).ifPresent(userId -> userAccountRepository.findById(userId)
                .filter(UserAccount::isSystemAccount)
                .ifPresent(system -> {
                    throw new DomainForbiddenException("error.skill.handover.systemOwned");
                }));
    }

    private void assertInitiatorCondition(Skill skill,
                                          Long namespaceId,
                                          SkillHandoverKind kind,
                                          String initiatorId) {
        switch (kind) {
            case VOLUNTARY -> {
                boolean responsible = responsibilityResolver.isResponsible(skill, initiatorId);
                boolean activeMember = activeMember(namespaceId, initiatorId).isPresent();
                if (!responsible || !activeMember) {
                    throw new DomainForbiddenException("error.skill.handover.initiator.notResponsible");
                }
            }
            case RECOVERY -> {
                if (skill.isNamespaceOwned() || !hasRole(namespaceId, initiatorId, NamespaceRole.OWNER)) {
                    throw new DomainForbiddenException("error.skill.handover.initiator.notOwner");
                }
                String owner = skill.getOwnerId();
                if (owner == null || ownerStillActiveMember(namespaceId, owner)) {
                    throw new DomainConflictException("error.skill.handover.ownerStillActive");
                }
            }
            case GOVERNANCE -> {
                if (!skill.isNamespaceOwned()
                        || !hasRole(namespaceId, initiatorId, NamespaceRole.OWNER, NamespaceRole.ADMIN)) {
                    throw new DomainForbiddenException("error.skill.handover.initiator.notGovernance");
                }
            }
        }
    }

    private boolean ownerStillActiveMember(Long namespaceId, String ownerId) {
        boolean active = userAccountRepository.findById(ownerId).map(UserAccount::isActive).orElse(false);
        return active && memberRepository.findByNamespaceIdAndUserId(namespaceId, ownerId).isPresent();
    }

    private void requireRecipient(Long namespaceId, String userId) {
        UserAccount user = userAccountRepository.findById(userId)
                .filter(account -> account.isActive() && !account.isSystemAccount())
                .orElseThrow(() -> new DomainBadRequestException("error.skill.handover.recipient.ineligible", userId));
        activeMember(namespaceId, user.getId())
                .orElseThrow(() -> new DomainBadRequestException("error.skill.handover.recipient.notMember", userId));
    }

    private Optional<NamespaceMember> activeMember(Long namespaceId, String userId) {
        if (userAccountRepository.findById(userId).filter(UserAccount::isActive).isEmpty()) {
            return Optional.empty();
        }
        return memberRepository.findByNamespaceIdAndUserId(namespaceId, userId);
    }

    private boolean hasRole(Long namespaceId, String userId, NamespaceRole... roles) {
        return memberRepository.findByNamespaceIdAndUserId(namespaceId, userId)
                .map(NamespaceMember::getRole)
                .map(role -> {
                    for (NamespaceRole allowed : roles) {
                        if (role == allowed) {
                            return true;
                        }
                    }
                    return false;
                })
                .orElse(false);
    }

    private void requireReason(SkillHandoverKind kind, String reason) {
        if (kind != SkillHandoverKind.VOLUNTARY && (reason == null || reason.isBlank())) {
            throw new DomainBadRequestException("error.skill.handover.reason.required");
        }
    }

    private Namespace lockActiveNamespace(Long namespaceId) {
        Namespace namespace = namespaceRepository.findLockedById(namespaceId)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.notFound", namespaceId));
        if (namespace.getStatus() != NamespaceStatus.ACTIVE) {
            throw new DomainBadRequestException("error.skill.handover.namespaceInactive");
        }
        return namespace;
    }

    private SkillHandoverRequest lockRequest(Long requestId) {
        return requestRepository.findLockedById(requestId)
                .orElseThrow(() -> new DomainBadRequestException("error.skill.handover.request.notFound", requestId));
    }

    private Skill lockSkill(Long skillId) {
        return skillRepository.findLockedById(skillId)
                .orElseThrow(() -> new DomainBadRequestException("error.skill.notFound", skillId));
    }

    /** Locks user rows in ascending ID order, which is the order used by membership and admin flows. */
    private void lockUsers(List<String> userIds) {
        List<String> distinct = new ArrayList<>(userIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList());
        distinct.sort(Comparator.naturalOrder());
        for (String userId : distinct) {
            userAccountRepository.findLockedById(userId);
        }
    }

    /**
     * Paged recipient search for one Skill: only active, non-system members who are not the current
     * responsible user (REQ-HO-02). The caller must be the responsible user or namespace governance.
     */
    public Page<SkillHandoverRecipient> searchRecipients(Long skillId,
                                                         String requesterId,
                                                         String keyword,
                                                         Pageable pageable) {
        Skill skill = skillRepository.findById(skillId)
                .orElseThrow(() -> new DomainBadRequestException("error.skill.notFound", skillId));
        Namespace namespace = namespaceRepository.findById(skill.getNamespaceId())
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.notFound", skill.getNamespaceId()));
        boolean responsible = responsibilityResolver.isResponsible(skill, requesterId);
        boolean governance = hasRole(namespace.getId(), requesterId, NamespaceRole.OWNER, NamespaceRole.ADMIN);
        if (!responsible && !governance) {
            throw new DomainForbiddenException("error.skill.handover.recipients.denied");
        }

        String excluded = responsibilityResolver.responsibleUser(skill).orElse("");
        Page<NamespaceMember> members = keyword == null || keyword.isBlank()
                ? memberRepository.searchEligibleMembers(namespace.getId(), excluded, pageable)
                : memberRepository.searchEligibleMembersByKeyword(
                        namespace.getId(), keyword.trim(), excluded, pageable);
        Map<String, UserAccount> accounts = userAccountRepository.findByIdIn(
                        members.getContent().stream()
                                .map(NamespaceMember::getUserId)
                                .toList())
                .stream()
                .collect(Collectors.toMap(UserAccount::getId, account -> account));
        return members.map(member -> {
            UserAccount account = accounts.get(member.getUserId());
            return new SkillHandoverRecipient(
                    member.getUserId(),
                    account == null ? member.getUserId() : account.getDisplayName(),
                    account == null ? null : account.getAvatarUrl(),
                    member.getRole());
        });
    }

    /**
     * Which handover kinds this user may start for the Skill, in the order the UI should offer them.
     * Returns an empty list instead of throwing, so a Skill page can hide the action entirely.
     */
    @Transactional(readOnly = true)
    public List<SkillHandoverKind> eligibleKinds(Long skillId, String userId) {
        Skill skill = skillRepository.findById(skillId).orElse(null);
        if (skill == null || userId == null) {
            return List.of();
        }
        try {
            assertHandoverAllowed(skill);
        } catch (DomainForbiddenException ex) {
            return List.of();
        }
        Namespace namespace = namespaceRepository.findById(skill.getNamespaceId()).orElse(null);
        if (namespace == null || namespace.getStatus() != NamespaceStatus.ACTIVE) {
            return List.of();
        }
        List<SkillHandoverKind> kinds = new ArrayList<>();
        for (SkillHandoverKind kind : SkillHandoverKind.values()) {
            try {
                assertInitiatorCondition(skill, namespace.getId(), kind, userId);
                kinds.add(kind);
            } catch (DomainBadRequestException | DomainForbiddenException | DomainConflictException ignored) {
                // Not available to this user right now; the next kind may still be.
            }
        }
        // A Skill with a pending request cannot start another one (REQ-HO-03).
        if (requestRepository.findPendingBySkillId(skillId).isPresent()) {
            return List.of();
        }
        return List.copyOf(kinds);
    }

    /** The pending request for one Skill, if any (REQ-HO-03 keeps it to one). */
    @Transactional(readOnly = true)
    public Optional<SkillHandoverRequest> pendingForSkill(Long skillId) {
        return requestRepository.findPendingBySkillId(skillId);
    }

    /** Requests awaiting this user's decision, newest first. */
    @Transactional(readOnly = true)
    public Page<SkillHandoverRequest> listReceived(String userId, Pageable pageable) {
        return requestRepository.findPageByRecipient(userId, pageable);
    }

    /** Requests this user started, newest first. */
    @Transactional(readOnly = true)
    public Page<SkillHandoverRequest> listInitiated(String userId, Pageable pageable) {
        return requestRepository.findPageByInitiator(userId, pageable);
    }

    /** Marks overdue pending requests EXPIRED; returns how many moved (REQ-HO-10). */
    @Transactional
    public int expireDue(int limit) {
        Instant now = Instant.now(clock);
        int expired = 0;
        for (SkillHandoverRequest preview : requestRepository.findDue(now, limit)) {
            SkillHandoverRequest request = requestRepository.findLockedById(preview.getId()).orElse(null);
            if (request == null || !request.isPending()) {
                continue;
            }
            request.expire(now);
            if (request.getStatus() != SkillHandoverStatus.EXPIRED) {
                continue;
            }
            requestRepository.save(request);
            audit(null, "SKILL_HANDOVER_EXPIRED", request, null, null);
            publishDecided(request, null, now);
            expired++;
        }
        return expired;
    }

    /** A removed member can no longer start or accept a request in that namespace. */
    @Transactional
    public int invalidateForMembershipLoss(Long namespaceId, String userId, String note) {
        return invalidatePending(
                requestRepository.findPendingByNamespaceAndUserInvolved(namespaceId, userId), note);
    }

    /** A disabled account can no longer take part in any pending handover. */
    @Transactional
    public int invalidateForAccountStatus(String userId, String note) {
        return invalidatePending(requestRepository.findPendingByUserInvolved(userId), note);
    }

    private int invalidatePending(List<SkillHandoverRequest> previews, String note) {
        Instant now = Instant.now(clock);
        int invalidated = 0;
        for (SkillHandoverRequest preview : previews) {
            SkillHandoverRequest request = requestRepository.findLockedById(preview.getId()).orElse(null);
            if (request == null || !request.isPending()) {
                continue;
            }
            invalidate(request, note, now);
            invalidated++;
        }
        return invalidated;
    }

    private void auditExpiryIfNeeded(SkillHandoverRequest request, Instant now) {
        if (request.getStatus() == SkillHandoverStatus.EXPIRED) {
            audit(null, "SKILL_HANDOVER_EXPIRED", request, null, null);
            publishDecided(request, null, now);
        }
    }

    private void audit(String actor, String action, SkillHandoverRequest request, Skill skill, String note) {
        String detail = AuditDetail.builder()
                .put("requestId", request.getId())
                .put("skillId", request.getSkillId())
                .put("kind", request.getKind().name())
                .put("status", request.getStatus().name())
                .put("toUserId", request.getToUserId())
                .put("reason", request.getReason())
                .put("fromOwnershipType", request.getFromOwnershipType().name())
                .put("fromOwnerId", request.getFromOwnerId())
                .put("fromMaintainerId", request.getFromMaintainerId())
                .put("fromOwnershipRevision", request.getFromOwnershipRevision())
                .put("currentOwnershipType", skill == null ? null : skill.getOwnershipType().name())
                .put("currentOwnerId", skill == null ? null : skill.getOwnerId())
                .put("currentMaintainerId", skill == null ? null : skill.getMaintainerId())
                .put("currentOwnershipRevision", skill == null ? null : skill.getOwnershipRevision())
                .put("note", note)
                .build();
        auditLogService.record(actor, action, "SKILL_HANDOVER_REQUEST", request.getId(), null, null, null, detail);
    }

    private void auditConversion(String actor, SkillHandoverRequest request, Snapshot before, Skill after) {
        String action = before.ownershipType == SkillOwnershipType.USER
                ? "SKILL_OWNERSHIP_CONVERTED" : "SKILL_MAINTAINER_CHANGED";
        String detail = AuditDetail.builder()
                .put("requestId", request.getId())
                .put("skillId", after.getId())
                .put("fromOwnershipType", before.ownershipType.name())
                .put("fromOwnerId", before.ownerId)
                .put("fromMaintainerId", before.maintainerId)
                .put("fromOwnershipRevision", before.revision)
                .put("toOwnershipType", after.getOwnershipType().name())
                .put("toOwnerId", after.getOwnerId())
                .put("toMaintainerId", after.getMaintainerId())
                .put("toOwnershipRevision", after.getOwnershipRevision())
                .build();
        auditLogService.record(actor, action, "SKILL", after.getId(), null, null, null, detail);
    }

    private void publishDecided(SkillHandoverRequest request, String previousResponsibleId, Instant now) {
        eventPublisher.publishEvent(new SkillHandoverDecidedEvent(request.getId(), request.getSkillId(),
                request.getNamespaceId(), request.getKind(), request.getStatus(), request.getInitiatedBy(),
                request.getToUserId(), previousResponsibleId, now));
    }

    private record Snapshot(SkillOwnershipType ownershipType, String ownerId, String maintainerId, int revision) {
        static Snapshot of(Skill skill) {
            return new Snapshot(skill.getOwnershipType(), skill.getOwnerId(), skill.getMaintainerId(),
                    skill.getOwnershipRevision());
        }
    }

    private static boolean equalsNullable(String left, String right) {
        return left == null ? right == null : left.equals(right);
    }
}
