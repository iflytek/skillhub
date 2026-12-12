package com.iflytek.skillhub.domain.skill.handover;

import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.namespace.EffectiveNamespaceMember;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessGrantRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.review.ReviewAutoPublicationHandoff;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillOwnershipType;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.skill.service.SkillResponsibilityResolver;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.context.ApplicationEventPublisher;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

class SkillHandoverServiceTest {

    private static final long NAMESPACE_ID = 7L;
    private static final long SKILL_ID = 10L;
    private static final String OWNER = "owner-1";
    private static final String RECIPIENT = "recipient-1";

    private SkillRepository skillRepository;
    private SkillHandoverRequestRepository requestRepository;
    private NamespaceRepository namespaceRepository;
    private NamespaceMemberRepository memberRepository;
    private NamespaceAccessGrantRepository grants;
    private NamespaceAccessService namespaceAccessService;
    private UserAccountRepository userAccountRepository;
    private SkillResponsibilityResolver responsibilityResolver;
    private AuditLogService auditLogService;
    private ApplicationEventPublisher eventPublisher;
    private ReviewAutoPublicationHandoff autoPublicationHandoff;
    private SkillHandoverService service;

    private Skill skill;
    private Namespace namespace;

    @BeforeEach
    void setUp() throws Exception {
        skillRepository = mock(SkillRepository.class);
        requestRepository = mock(SkillHandoverRequestRepository.class);
        namespaceRepository = mock(NamespaceRepository.class);
        memberRepository = mock(NamespaceMemberRepository.class);
        grants = mock(NamespaceAccessGrantRepository.class);
        namespaceAccessService = new NamespaceAccessService(memberRepository, grants);
        userAccountRepository = mock(UserAccountRepository.class);
        responsibilityResolver = mock(SkillResponsibilityResolver.class);
        auditLogService = mock(AuditLogService.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        autoPublicationHandoff = mock(ReviewAutoPublicationHandoff.class);
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        service = new SkillHandoverService(skillRepository, requestRepository, namespaceRepository,
                namespaceAccessService, userAccountRepository, responsibilityResolver,
                auditLogService, eventPublisher, autoPublicationHandoff, clock);

        skill = new Skill(NAMESPACE_ID, "demo", OWNER, SkillVisibility.PUBLIC);
        setId(skill, SKILL_ID);
        setField(skill, "ownershipRevision", 3);
        namespace = new Namespace("team", "Team", OWNER);
        setId(namespace, NAMESPACE_ID);

        when(skillRepository.findById(SKILL_ID)).thenReturn(Optional.of(skill));
        when(skillRepository.findLockedById(SKILL_ID)).thenReturn(Optional.of(skill));
        when(namespaceRepository.findLockedById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(userAccountRepository.findById(OWNER)).thenReturn(Optional.of(user(OWNER)));
        when(userAccountRepository.findById(RECIPIENT)).thenReturn(Optional.of(user(RECIPIENT)));
        when(memberRepository.findByNamespaceIdAndUserId(NAMESPACE_ID, OWNER))
                .thenReturn(Optional.of(member(OWNER, NamespaceRole.OWNER)));
        when(memberRepository.findByNamespaceIdAndUserId(NAMESPACE_ID, RECIPIENT))
                .thenReturn(Optional.of(member(RECIPIENT, NamespaceRole.MEMBER)));
        when(responsibilityResolver.responsibleUser(skill)).thenReturn(Optional.of(OWNER));
        when(responsibilityResolver.isResponsible(skill, OWNER)).thenReturn(true);
        when(requestRepository.findPendingBySkillId(SKILL_ID)).thenReturn(Optional.empty());
        when(requestRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(skillRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void voluntaryStartCreatesAPendingRequestWithTheOwnershipSnapshot() {
        SkillHandoverRequest request = service.start(SKILL_ID, SkillHandoverKind.VOLUNTARY,
                RECIPIENT, OWNER, "please maintain");

        assertEquals(SkillHandoverStatus.PENDING, request.getStatus());
        assertEquals(SkillOwnershipType.USER, request.getFromOwnershipType());
        assertEquals(OWNER, request.getFromOwnerId());
        assertEquals(3, request.getFromOwnershipRevision());
        assertEquals(RECIPIENT, request.getToUserId());
    }

    @Test
    void aNonResponsibleUserCannotStartAVoluntaryRequest() {
        when(responsibilityResolver.isResponsible(skill, RECIPIENT)).thenReturn(false);

        assertThrows(DomainForbiddenException.class, () -> service.start(SKILL_ID,
                SkillHandoverKind.VOLUNTARY, RECIPIENT, RECIPIENT, "mine now"));
    }

    @Test
    void governanceStartLetsAnOwnerAssignASelfMaintainedSkillToThemselves() {
        Skill ownedByNamespace = Skill.namespaceOwned(NAMESPACE_ID, "demo", SkillVisibility.PUBLIC);
        setId(ownedByNamespace, SKILL_ID);
        ownedByNamespace.assignMaintainer("maintainer-1");
        when(skillRepository.findById(SKILL_ID)).thenReturn(Optional.of(ownedByNamespace));
        when(skillRepository.findLockedById(SKILL_ID)).thenReturn(Optional.of(ownedByNamespace));
        when(responsibilityResolver.responsibleUser(ownedByNamespace)).thenReturn(Optional.of("maintainer-1"));
        when(userAccountRepository.findById("maintainer-1")).thenReturn(Optional.of(user("maintainer-1")));
        when(responsibilityResolver.responsibleUser(ownedByNamespace)).thenReturn(Optional.of("maintainer-1"));
        // The initiator is an eligible recipient: not the current maintainer, active member of the namespace.
        when(responsibilityResolver.isResponsible(ownedByNamespace, OWNER)).thenReturn(false);

        SkillHandoverRequest request = service.start(SKILL_ID, SkillHandoverKind.GOVERNANCE,
                OWNER, OWNER, "take it back");

        assertEquals(SkillHandoverStatus.ACCEPTED, request.getStatus());
        assertTrue(ownedByNamespace.isNamespaceOwned());
        assertEquals(OWNER, ownedByNamespace.getMaintainerId());
        assertEquals(2, ownedByNamespace.getOwnershipRevision());
    }

    @Test
    void governanceStartAllowsAnAdminWhoOnlyHasAnActiveDirectoryGrant() {
        Skill ownedByNamespace = Skill.namespaceOwned(NAMESPACE_ID, "demo", SkillVisibility.PUBLIC);
        setId(ownedByNamespace, SKILL_ID);
        ownedByNamespace.assignMaintainer("maintainer-1");
        when(skillRepository.findById(SKILL_ID)).thenReturn(Optional.of(ownedByNamespace));
        when(skillRepository.findLockedById(SKILL_ID)).thenReturn(Optional.of(ownedByNamespace));
        when(responsibilityResolver.responsibleUser(ownedByNamespace)).thenReturn(Optional.of("maintainer-1"));
        when(responsibilityResolver.isResponsible(ownedByNamespace, "member-admin")).thenReturn(false);
        when(userAccountRepository.findById("maintainer-1")).thenReturn(Optional.of(user("maintainer-1")));
        when(userAccountRepository.findById("member-admin")).thenReturn(Optional.of(user("member-admin")));
        // No manual membership row: only an active source-owned grant makes this user an ADMIN.
        when(grants.findActiveRoleGrant(NAMESPACE_ID, "member-admin"))
                .thenReturn(Optional.of(NamespaceRole.ADMIN));

        SkillHandoverRequest request = service.start(SKILL_ID, SkillHandoverKind.GOVERNANCE,
                "member-admin", "member-admin", "directory admin takes over");

        assertEquals(SkillHandoverStatus.ACCEPTED, request.getStatus());
        assertEquals("member-admin", ownedByNamespace.getMaintainerId());
    }

    @Test
    void governanceAssignsANamespaceSkillLeftWithoutAMaintainer() {
        // A member's removal leaves a namespace-owned Skill with no maintainer (REQ-DEP-01).
        Skill orphaned = Skill.namespaceOwned(NAMESPACE_ID, "demo", SkillVisibility.PUBLIC);
        setId(orphaned, SKILL_ID);
        when(skillRepository.findById(SKILL_ID)).thenReturn(Optional.of(orphaned));
        when(skillRepository.findLockedById(SKILL_ID)).thenReturn(Optional.of(orphaned));
        when(responsibilityResolver.responsibleUser(orphaned)).thenReturn(Optional.empty());

        SkillHandoverRequest request = service.start(SKILL_ID, SkillHandoverKind.GOVERNANCE,
                RECIPIENT, OWNER, "maintainer left");

        assertEquals(SkillHandoverStatus.PENDING, request.getStatus());
        assertNull(request.getFromMaintainerId());
        assertNull(orphaned.getMaintainerId(), "nothing changes before the recipient accepts");

        when(requestRepository.findRoutingById(1L)).thenReturn(Optional.of(routing(request)));
        when(requestRepository.findLockedById(1L)).thenReturn(Optional.of(request));
        service.accept(1L, RECIPIENT);

        assertEquals(SkillHandoverStatus.ACCEPTED, request.getStatus());
        assertEquals(RECIPIENT, orphaned.getMaintainerId());
    }

    @Test
    void voluntaryHandoverStillNeedsAResponsibleUser() {
        when(responsibilityResolver.responsibleUser(skill)).thenReturn(Optional.empty());

        DomainForbiddenException error = assertThrows(DomainForbiddenException.class, () -> service.start(
                SKILL_ID, SkillHandoverKind.VOLUNTARY, RECIPIENT, OWNER, "please maintain"));

        assertEquals("error.skill.handover.noResponsible", error.messageCode());
    }

    @Test
    void recoveryRequiresTheOwnerToBeGone() {
        // The owner account is active and still a member: recovery is not available.
        assertThrows(DomainConflictException.class, () -> service.start(SKILL_ID,
                SkillHandoverKind.RECOVERY, RECIPIENT, OWNER, "owner left"));
    }

    @Test
    void acceptConvertsTheSkillAndRecordsTheDecision() {
        SkillHandoverRequest request = pendingRequest();
        when(requestRepository.findRoutingById(1L)).thenReturn(Optional.of(routing(request)));
        when(requestRepository.findLockedById(1L)).thenReturn(Optional.of(request));

        service.accept(1L, RECIPIENT);

        assertEquals(SkillHandoverStatus.ACCEPTED, request.getStatus());
        assertTrue(skill.isNamespaceOwned());
        assertNull(skill.getOwnerId());
        assertEquals(RECIPIENT, skill.getMaintainerId());
        assertEquals(4, skill.getOwnershipRevision());
    }

    @Test
    void acceptRemovesAutomaticApprovalEligibilityOfTheSkill() {
        SkillHandoverRequest request = pendingRequest();
        when(requestRepository.findRoutingById(1L)).thenReturn(Optional.of(routing(request)));
        when(requestRepository.findLockedById(1L)).thenReturn(Optional.of(request));

        service.accept(1L, RECIPIENT);

        verify(autoPublicationHandoff).handOffSkill(SKILL_ID);
    }

    @Test
    void acceptInvalidatesARequestWhoseOwnershipSnapshotIsStale() {
        SkillHandoverRequest request = pendingRequest();
        setField(skill, "ownershipRevision", 4);
        when(requestRepository.findRoutingById(1L)).thenReturn(Optional.of(routing(request)));
        when(requestRepository.findLockedById(1L)).thenReturn(Optional.of(request));

        assertThrows(DomainConflictException.class, () -> service.accept(1L, RECIPIENT));

        assertEquals(SkillHandoverStatus.INVALIDATED, request.getStatus());
        assertEquals(SkillOwnershipType.USER, skill.getOwnershipType());
        assertEquals(OWNER, skill.getOwnerId());
    }

    @Test
    void aDecidedRequestCannotBeAcceptedAgain() {
        SkillHandoverRequest request = pendingRequest();
        request.accept(RECIPIENT, Instant.parse("2026-12-01T00:01:00Z"));
        when(requestRepository.findRoutingById(1L)).thenReturn(Optional.of(routing(request)));
        when(requestRepository.findLockedById(1L)).thenReturn(Optional.of(request));

        assertThrows(DomainConflictException.class, () -> service.accept(1L, RECIPIENT));
        assertEquals(SkillOwnershipType.USER, skill.getOwnershipType());
        assertEquals(OWNER, skill.getOwnerId());
        assertEquals(3, skill.getOwnershipRevision());
    }

    private static com.iflytek.skillhub.domain.skill.handover.SkillHandoverRouting routing(
            SkillHandoverRequest request) {
        return new com.iflytek.skillhub.domain.skill.handover.SkillHandoverRouting(
                request.getNamespaceId(), request.getFromOwnerId(), request.getFromMaintainerId());
    }

    @Test
    void aGovernanceRequestCanBeCancelledByANamespaceOwner() {
        SkillHandoverRequest request = SkillHandoverRequest.start(
                SKILL_ID, NAMESPACE_ID, SkillHandoverKind.GOVERNANCE, SkillOwnershipType.NAMESPACE,
                null, "maintainer-1", 1, RECIPIENT, "owner-2", "reassign",
                Instant.parse("2026-12-01T00:00:00Z"), Instant.parse("2026-12-15T00:00:00Z"));
        when(requestRepository.findById(1L)).thenReturn(Optional.of(request));
        when(requestRepository.findLockedById(1L)).thenReturn(Optional.of(request));
        when(memberRepository.findByNamespaceIdAndUserId(NAMESPACE_ID, OWNER))
                .thenReturn(Optional.of(member(OWNER, NamespaceRole.OWNER)));

        service.cancel(1L, OWNER);

        assertEquals(SkillHandoverStatus.CANCELLED, request.getStatus());
        assertEquals(OWNER, request.getDecidedBy());
    }

    @Test
    void acceptWritesAuditAndPublishesAfterTheDecision() {
        SkillHandoverRequest request = pendingRequest();
        when(requestRepository.findRoutingById(1L)).thenReturn(Optional.of(routing(request)));
        when(requestRepository.findLockedById(1L)).thenReturn(Optional.of(request));

        service.accept(1L, RECIPIENT);

        verify(auditLogService).record(eq(RECIPIENT), eq("SKILL_HANDOVER_ACCEPTED"),
                eq("SKILL_HANDOVER_REQUEST"), eq(1L), isNull(), isNull(), isNull(), anyString());
        verify(auditLogService).record(eq(RECIPIENT), eq("SKILL_OWNERSHIP_CONVERTED"),
                eq("SKILL"), eq(SKILL_ID), isNull(), isNull(), isNull(), anyString());
        verify(eventPublisher).publishEvent(any(com.iflytek.skillhub.domain.event.SkillHandoverDecidedEvent.class));
    }

    @Test
    void expireDueMarksOverdueRequestsAndNotifiesTheInitiator() throws Exception {
        SkillHandoverRequest overdue = pendingRequest();
        setField(overdue, "expiresAt", Instant.parse("2026-11-30T00:00:00Z"));
        when(requestRepository.findDue(any(), anyInt())).thenReturn(List.of(overdue));
        when(requestRepository.findLockedById(1L)).thenReturn(Optional.of(overdue));

        int expired = service.expireDue(100);

        assertEquals(1, expired);
        assertEquals(SkillHandoverStatus.EXPIRED, overdue.getStatus());
        verify(auditLogService).record(isNull(), eq("SKILL_HANDOVER_EXPIRED"),
                eq("SKILL_HANDOVER_REQUEST"), eq(1L), isNull(), isNull(), isNull(), anyString());
        verify(eventPublisher).publishEvent(any(com.iflytek.skillhub.domain.event.SkillHandoverDecidedEvent.class));
    }

    @Test
    void membershipLossInvalidatesPendingRequestsInThatNamespace() {
        SkillHandoverRequest request = pendingRequest();
        when(requestRepository.findPendingByNamespaceAndUserInvolved(NAMESPACE_ID, OWNER))
                .thenReturn(List.of(request));
        when(requestRepository.findLockedById(1L)).thenReturn(Optional.of(request));

        int invalidated = service.invalidateForMembershipLoss(NAMESPACE_ID, OWNER, "MEMBER_REMOVED");

        assertEquals(1, invalidated);
        assertEquals(SkillHandoverStatus.INVALIDATED, request.getStatus());
        verify(auditLogService).record(isNull(), eq("SKILL_HANDOVER_INVALIDATED"),
                eq("SKILL_HANDOVER_REQUEST"), eq(1L), isNull(), isNull(), isNull(), anyString());
        verify(eventPublisher).publishEvent(any(com.iflytek.skillhub.domain.event.SkillHandoverDecidedEvent.class));
    }

    @Test
    void recipientsExcludeTheResponsibleUserAndCarryProfileData() {
        when(namespaceRepository.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(grants.searchMembers(NAMESPACE_ID, OWNER, "   ", PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(new EffectiveNamespaceMember(
                        RECIPIENT, "Recipient Name", null, NamespaceRole.MEMBER))));

        Page<SkillHandoverRecipient> page = service.searchRecipients(
                SKILL_ID, OWNER, "   ", PageRequest.of(0, 20));

        assertEquals(1, page.getTotalElements());
        assertEquals(RECIPIENT, page.getContent().get(0).userId());
        assertEquals("Recipient Name", page.getContent().get(0).displayName());
        assertEquals(NamespaceRole.MEMBER, page.getContent().get(0).role());
        verify(grants).searchMembers(NAMESPACE_ID, OWNER, "   ", PageRequest.of(0, 20));
    }

    @Test
    void recipientsAreSearchableByTrimmedKeyword() {
        when(namespaceRepository.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(grants.searchMembers(NAMESPACE_ID, OWNER, "  rec  ", PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(new EffectiveNamespaceMember(
                        RECIPIENT, "Recipient Name", null, NamespaceRole.MEMBER))));

        service.searchRecipients(SKILL_ID, OWNER, "  rec  ", PageRequest.of(0, 20));

        verify(grants).searchMembers(NAMESPACE_ID, OWNER, "  rec  ", PageRequest.of(0, 20));
    }

    @Test
    void anUnrelatedUserCannotSearchRecipients() {
        when(namespaceRepository.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(responsibilityResolver.isResponsible(skill, RECIPIENT)).thenReturn(false);
        when(memberRepository.findByNamespaceIdAndUserId(NAMESPACE_ID, RECIPIENT))
                .thenReturn(Optional.of(member(RECIPIENT, NamespaceRole.MEMBER)));

        assertThrows(DomainForbiddenException.class, () -> service.searchRecipients(
                SKILL_ID, RECIPIENT, null, PageRequest.of(0, 20)));
        verifyNoInteractions(userAccountRepository);
    }

    @Test
    void startWritesTheRequestedAuditAndEvent() {
        service.start(SKILL_ID, SkillHandoverKind.VOLUNTARY, RECIPIENT, OWNER, null);

        verify(auditLogService).record(eq(OWNER), eq("SKILL_HANDOVER_REQUESTED"),
                eq("SKILL_HANDOVER_REQUEST"), any(), isNull(), isNull(), isNull(), anyString());
        verify(eventPublisher).publishEvent(any(com.iflytek.skillhub.domain.event.SkillHandoverRequestedEvent.class));
    }

    @Test
    void anArchivedSkillStaysArchivedThroughHandover() {
        // REQ-HO-08: an archived Skill may be handed over and must stay archived afterwards.
        skill.setStatus(com.iflytek.skillhub.domain.skill.SkillStatus.ARCHIVED);
        SkillHandoverRequest request = pendingRequest();
        when(requestRepository.findRoutingById(1L)).thenReturn(Optional.of(routing(request)));
        when(requestRepository.findLockedById(1L)).thenReturn(Optional.of(request));

        service.accept(1L, RECIPIENT);

        assertEquals(com.iflytek.skillhub.domain.skill.SkillStatus.ARCHIVED, skill.getStatus());
        assertEquals(RECIPIENT, skill.getMaintainerId());
    }

    @Test
    void aHiddenSkillStaysHiddenAndHandoverGrantsNoUnhide() {
        // REQ-HO-08 / REQ-HO-13: a hidden Skill may be handed over without being unhidden first,
        // and the handover itself must not unhide it.
        skill.setHidden(true);
        SkillHandoverRequest request = pendingRequest();
        when(requestRepository.findRoutingById(1L)).thenReturn(Optional.of(routing(request)));
        when(requestRepository.findLockedById(1L)).thenReturn(Optional.of(request));

        service.accept(1L, RECIPIENT);

        assertTrue(skill.isHidden());
        assertEquals(RECIPIENT, skill.getMaintainerId());
        // Nothing in the completion path touches publication or promotion state either.
        assertNull(skill.getLatestVersionId());
    }

    @Test
    void aHiddenSkillCanBeHandedOverWithoutBeingUnhiddenFirst() {
        // REQ-HO-08: starting a handover on a hidden Skill is allowed; hiding is not a blocker.
        skill.setHidden(true);
        when(requestRepository.findPendingBySkillId(SKILL_ID)).thenReturn(Optional.empty());

        SkillHandoverRequest started = service.start(
                SKILL_ID, SkillHandoverKind.VOLUNTARY, RECIPIENT, OWNER, "please maintain");

        assertEquals(SkillHandoverStatus.PENDING, started.getStatus());
        assertTrue(skill.isHidden());
    }

    @Test
    void aHandoverThatWouldLeaveTheRecipientWithSameSlugRecordsIsRefused() {
        // REQ-ADDR-04: completion makes the Skill namespace-owned, so a personal record of the same
        // slug held by the recipient would force slug-only resolution to choose between them.
        Skill recipientRecord = new Skill(NAMESPACE_ID, "demo", RECIPIENT, SkillVisibility.PRIVATE);
        setId(recipientRecord, 99L);
        when(skillRepository.findByNamespaceIdAndSlug(NAMESPACE_ID, "demo"))
                .thenReturn(List.of(skill, recipientRecord));

        DomainConflictException conflict = assertThrows(DomainConflictException.class,
                () -> service.start(SKILL_ID, SkillHandoverKind.VOLUNTARY, RECIPIENT, OWNER, "please maintain"));

        assertEquals("error.skill.handover.sameSlugConflict", conflict.messageCode());
        verify(requestRepository, never()).save(any());
    }

    @Test
    void aHandoverThatWouldLeaveTheFormerOwnerWithSameSlugRecordsIsRefused() {
        // The former owner keeps a personal record under the same slug, so the same ambiguity applies.
        Skill formerOwnerRecord = new Skill(NAMESPACE_ID, "demo", OWNER, SkillVisibility.PRIVATE);
        setId(formerOwnerRecord, 98L);
        when(skillRepository.findByNamespaceIdAndSlug(NAMESPACE_ID, "demo"))
                .thenReturn(List.of(skill, formerOwnerRecord));

        DomainConflictException conflict = assertThrows(DomainConflictException.class,
                () -> service.start(SKILL_ID, SkillHandoverKind.VOLUNTARY, RECIPIENT, OWNER, "please maintain"));

        assertEquals("error.skill.handover.sameSlugConflict", conflict.messageCode());
    }

    @Test
    void anUnrelatedSameSlugRecordDoesNotBlockTheHandover() {
        // A third party's same-slug record is exactly the case exact addressing already resolves.
        Skill unrelated = new Skill(NAMESPACE_ID, "demo", "stranger", SkillVisibility.PRIVATE);
        setId(unrelated, 97L);
        when(skillRepository.findByNamespaceIdAndSlug(NAMESPACE_ID, "demo"))
                .thenReturn(List.of(skill, unrelated));
        when(requestRepository.findPendingBySkillId(SKILL_ID)).thenReturn(Optional.empty());

        SkillHandoverRequest started = service.start(
                SKILL_ID, SkillHandoverKind.VOLUNTARY, RECIPIENT, OWNER, "please maintain");

        assertEquals(SkillHandoverStatus.PENDING, started.getStatus());
    }

    @Test
    void completionReChecksTheSameSlugConflict() {
        // REQ-HO-04: every condition is re-checked under the lock at completion.
        SkillHandoverRequest request = pendingRequest();
        when(requestRepository.findRoutingById(1L)).thenReturn(Optional.of(routing(request)));
        when(requestRepository.findLockedById(1L)).thenReturn(Optional.of(request));
        Skill recipientRecord = new Skill(NAMESPACE_ID, "demo", RECIPIENT, SkillVisibility.PRIVATE);
        setId(recipientRecord, 96L);
        when(skillRepository.findByNamespaceIdAndSlug(NAMESPACE_ID, "demo"))
                .thenReturn(List.of(skill, recipientRecord));

        DomainConflictException conflict = assertThrows(DomainConflictException.class,
                () -> service.accept(1L, RECIPIENT));

        assertEquals("error.skill.handover.sameSlugConflict", conflict.messageCode());
        assertEquals(SkillOwnershipType.USER, skill.getOwnershipType());
    }

    private SkillHandoverRequest pendingRequest() {
        SkillHandoverRequest request = SkillHandoverRequest.start(
                SKILL_ID, NAMESPACE_ID, SkillHandoverKind.VOLUNTARY, SkillOwnershipType.USER,
                OWNER, null, 3, RECIPIENT, OWNER, "please maintain",
                Instant.parse("2026-12-01T00:00:00Z"), Instant.parse("2026-12-15T00:00:00Z"));
        setId(request, 1L);
        return request;
    }

    private static UserAccount user(String id) {
        return new UserAccount(id, id, id + "@example.test", null);
    }

    private static NamespaceMember member(String userId, NamespaceRole role) {
        return new NamespaceMember(NAMESPACE_ID, userId, role);
    }

    private static void setId(Object target, Long id) {
        setField(target, "id", id);
    }

    private static void setField(Object target, String name, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
