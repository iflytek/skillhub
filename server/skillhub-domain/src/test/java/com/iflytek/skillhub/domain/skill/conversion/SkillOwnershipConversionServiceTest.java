package com.iflytek.skillhub.domain.skill.conversion;

import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.event.SkillResponsibilityChangedEvent;
import com.iflytek.skillhub.domain.review.ReviewAutoPublicationHandoff;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Conversion of a departed member's recorded responsibilities (REQ-DEP-08, REQ-DEP-09).
 *
 * <p>The cases mirror the spec scenarios: the plain conversion result, a retry after the Skill was
 * reassigned, and the restriction that a rejoin alone does not clear.
 */
class SkillOwnershipConversionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T00:00:00Z");

    private final SkillOwnershipConversionRepository repository = mock(SkillOwnershipConversionRepository.class);
    private final SkillRepository skillRepository = mock(SkillRepository.class);
    private final AuditLogService auditLogService = mock(AuditLogService.class);
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final ReviewAutoPublicationHandoff autoPublicationHandoff = mock(ReviewAutoPublicationHandoff.class);
    /**
     * Stands in for the Spring proxy: hands back this same instance, as the real proxy would. The
     * batch path calls through it so each item gets its own transaction in production.
     */
    @SuppressWarnings("unchecked")
    private final org.springframework.beans.factory.ObjectProvider<SkillOwnershipConversionService> self =
            mock(org.springframework.beans.factory.ObjectProvider.class);
    private final SkillOwnershipConversionService service = new SkillOwnershipConversionService(
            repository, skillRepository, auditLogService, eventPublisher, autoPublicationHandoff,
            Clock.fixed(NOW, ZoneOffset.UTC), self);

    @BeforeEach
    void wireSelf() {
        when(self.getObject()).thenReturn(service);
    }

    @BeforeEach
    void stubEventSave() {
        when(repository.save(any(SkillOwnershipConversion.class))).thenAnswer(call -> {
            SkillOwnershipConversion conversion = call.getArgument(0);
            setId(conversion, 11L);
            return conversion;
        });
        when(repository.saveItem(any(SkillOwnershipConversionItem.class)))
                .thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void removalRegistersItsEventAndTheRecordedResponsibilities() {
        when(repository.registerItems(11L, 3L, "leaver")).thenReturn(2);

        Long eventId = service.registerRemoval(3L, "leaver", "admin", "MEMBER_REMOVED");

        assertEquals(11L, eventId);
        verify(repository).registerItems(11L, 3L, "leaver");
        verify(auditLogService).record(eq("admin"), eq("SKILL_OWNERSHIP_CONVERSION_REGISTERED"),
                eq("SKILL_OWNERSHIP_CONVERSION"), eq(11L), any(), any(), any(), any());
    }

    @Test
    void everyAccessLossRegistersItsOwnEventWithTheCurrentOperatorAndReason() {
        service.registerRemoval(3L, "leaver", "first-admin", "ACCOUNT_INACTIVE");
        service.registerRemoval(3L, "leaver", "second-admin", "MEMBER_REMOVED");

        ArgumentCaptor<SkillOwnershipConversion> events =
                ArgumentCaptor.forClass(SkillOwnershipConversion.class);
        verify(repository, times(2)).save(events.capture());
        assertEquals(List.of("first-admin", "second-admin"),
                events.getAllValues().stream().map(SkillOwnershipConversion::getOperatorId).toList());
        assertEquals(List.of("ACCOUNT_INACTIVE", "MEMBER_REMOVED"),
                events.getAllValues().stream().map(SkillOwnershipConversion::getReason).toList());
        verify(repository, times(2)).registerItems(11L, 3L, "leaver");
        verify(repository, times(2)).completeIfFinished(11L);
        verify(auditLogService, times(2)).record(
                any(), eq("SKILL_OWNERSHIP_CONVERSION_REGISTERED"),
                eq("SKILL_OWNERSHIP_CONVERSION"), eq(11L), any(), any(), any(), any());
    }

    @Test
    void ownerItemConvertsTheSkillToNamespaceOwnershipWithoutAMaintainer() {
        Skill skill = userOwned(7L, "leaver", 3L);
        SkillOwnershipConversionItem item = item(21L, 7L, SkillConversionResponsibility.OWNER, 0);
        when(repository.findItemById(21L)).thenReturn(Optional.of(item));
        when(skillRepository.findLockedById(7L)).thenReturn(Optional.of(skill));

        assertTrue(service.convertItem(21L));

        assertTrue(skill.isNamespaceOwned());
        assertNull(skill.getOwnerId());
        assertNull(skill.getMaintainerId());
        assertEquals(SkillVisibility.PRIVATE, skill.getVisibility(), "visibility must not change");
        assertEquals(SkillConversionItemStatus.DONE, item.getStatus());
        ArgumentCaptor<SkillResponsibilityChangedEvent> events =
                ArgumentCaptor.forClass(SkillResponsibilityChangedEvent.class);
        verify(eventPublisher).publishEvent(events.capture());
        assertEquals(7L, events.getValue().skillId());
        verify(autoPublicationHandoff).handOffSkill(7L);
    }

    @Test
    void maintainerItemClearsTheAssignmentWithoutReplacingIt() {
        Skill skill = namespaceOwned(8L, 3L, "leaver");
        int revision = skill.getOwnershipRevision();
        SkillOwnershipConversionItem item = item(22L, 8L, SkillConversionResponsibility.MAINTAINER, revision);
        when(repository.findItemById(22L)).thenReturn(Optional.of(item));
        when(skillRepository.findLockedById(8L)).thenReturn(Optional.of(skill));

        assertTrue(service.convertItem(22L));

        assertTrue(skill.isNamespaceOwned());
        assertNull(skill.getMaintainerId());
        assertEquals(revision + 1, skill.getOwnershipRevision());
        assertEquals(SkillConversionItemStatus.DONE, item.getStatus());
    }

    @Test
    void itemIsSkippedWhenTheResponsibilityChangedAfterRemoval() {
        Skill reassigned = userOwned(7L, "someone-else", 3L);
        // The recorded revision is stale: a later handover or governance assignment moved it.
        SkillOwnershipConversionItem item = item(23L, 7L, SkillConversionResponsibility.OWNER, 4);
        when(repository.findItemById(23L)).thenReturn(Optional.of(item));
        when(skillRepository.findLockedById(7L)).thenReturn(Optional.of(reassigned));

        assertTrue(service.convertItem(23L));

        assertEquals("someone-else", reassigned.getOwnerId(), "the new holder must not be cleared");
        assertEquals(SkillConversionItemStatus.SKIPPED_CHANGED, item.getStatus());
        verify(skillRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void finishedItemIsNotProcessedAgain() {
        SkillOwnershipConversionItem done = item(24L, 7L, SkillConversionResponsibility.OWNER, 0);
        done.markDone(NOW);
        when(repository.findItemById(24L)).thenReturn(Optional.of(done));

        assertFalse(service.convertItem(24L));

        verify(skillRepository, never()).findLockedById(anyLong());
    }

    @Test
    void restrictionHoldsOnlyWhileTheItemIsPendingAndTheRevisionIsCurrent() {
        Skill skill = userOwned(7L, "leaver", 3L);
        when(repository.findPendingRestriction(7L, "leaver", SkillConversionResponsibility.OWNER))
                .thenReturn(Optional.of(new SkillConversionRestriction(
                        7L, "leaver", SkillConversionResponsibility.OWNER, skill.getOwnershipRevision())));

        assertTrue(service.isRestricted(skill, "leaver"));
        assertFalse(service.isRestricted(skill, "someone-else"));

        // A later valid assignment advances the revision, which ends the restriction.
        skill.convertToNamespaceOwned("leaver");
        assertFalse(service.isRestricted(skill, "leaver"));
    }

    private SkillOwnershipConversionItem item(Long id,
                                              Long skillId,
                                              SkillConversionResponsibility responsibility,
                                              int revision) {
        SkillOwnershipConversionItem item = new SkillOwnershipConversionItem(
                11L, skillId, 3L, responsibility, revision);
        setId(item, id);
        return item;
    }

    private static Skill userOwned(Long id, String ownerId, Long namespaceId) {
        Skill skill = new Skill(namespaceId, "skill-" + id, ownerId, SkillVisibility.PRIVATE);
        setId(skill, id);
        return skill;
    }

    private static Skill namespaceOwned(Long id, Long namespaceId, String maintainerId) {
        Skill skill = Skill.namespaceOwned(namespaceId, "skill-" + id, SkillVisibility.PRIVATE);
        skill.assignMaintainer(maintainerId);
        setId(skill, id);
        return skill;
    }

    private static void setId(Object target, Long id) {
        try {
            var field = target.getClass().getDeclaredField("id");
            field.setAccessible(true);
            field.set(target, id);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
