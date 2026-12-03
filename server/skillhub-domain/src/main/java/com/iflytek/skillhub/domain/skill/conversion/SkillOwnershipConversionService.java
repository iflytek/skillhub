package com.iflytek.skillhub.domain.skill.conversion;

import com.iflytek.skillhub.domain.audit.AuditDetail;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.event.SkillResponsibilityChangedEvent;
import com.iflytek.skillhub.domain.review.ReviewAutoPublicationHandoff;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * Records what a member removal has to convert and converts it afterwards (REQ-DEP-02, REQ-DEP-08,
 * REQ-DEP-09).
 *
 * <p>Registration runs inside the removal transaction and is one set-based insert per
 * responsibility, so removal never loops over Skills. Conversion runs in bounded batches, locks the
 * Skill, compares the recorded {@code ownership_revision} and only touches a Skill whose
 * responsibility is still the recorded one. Every item is idempotent by status, so retries are safe.
 */
@Service
public class SkillOwnershipConversionService {

    private final SkillOwnershipConversionRepository repository;
    private final SkillRepository skillRepository;
    private final AuditLogService auditLogService;
    private final ApplicationEventPublisher eventPublisher;
    private final ReviewAutoPublicationHandoff autoPublicationHandoff;
    private final Clock clock;
    /** This bean through its proxy, so a batch converts each item in its own transaction. */
    private final ObjectProvider<SkillOwnershipConversionService> self;

    public SkillOwnershipConversionService(SkillOwnershipConversionRepository repository,
                                           SkillRepository skillRepository,
                                           AuditLogService auditLogService,
                                           ApplicationEventPublisher eventPublisher,
                                           ReviewAutoPublicationHandoff autoPublicationHandoff,
                                           Clock clock,
                                           ObjectProvider<SkillOwnershipConversionService> self) {
        this.repository = repository;
        this.skillRepository = skillRepository;
        this.auditLogService = auditLogService;
        this.eventPublisher = eventPublisher;
        this.autoPublicationHandoff = autoPublicationHandoff;
        this.clock = clock;
        this.self = self;
    }

    /**
     * Records the removal event and every responsibility it takes away. Callers must hold the
     * member's user lock and then the namespace row lock, and must call this inside the same
     * transaction as the membership deletion (REQ-DEP-09).
     *
     * @return the new event id
     */
    @Transactional
    public Long registerRemoval(Long namespaceId, String removedUserId, String operatorUserId, String reason) {
        SkillOwnershipConversion conversion =
                repository.save(new SkillOwnershipConversion(namespaceId, removedUserId, operatorUserId, reason));
        int items = repository.registerItems(conversion.getId(), namespaceId, removedUserId);
        auditLogService.record(operatorUserId, "SKILL_OWNERSHIP_CONVERSION_REGISTERED",
                "SKILL_OWNERSHIP_CONVERSION", conversion.getId(), null, null, null,
                AuditDetail.builder()
                        .put("namespaceId", namespaceId)
                        .put("removedUserId", removedUserId)
                        .put("reason", reason)
                        .put("items", items)
                        .build());
        return conversion.getId();
    }

    /**
     * Converts up to {@code limit} recorded items. Each item runs in its own transaction so one
     * failure cannot undo the others.
     *
     * @return how many items reached a terminal state
     */
    public int convertBatch(int limit) {
        // Deliberately not transactional: each item must commit or roll back on its own, so one
        // failing item cannot undo the others. Calling convertItem directly here would bypass the
        // proxy and fold the whole batch into one transaction, so go through the bean.
        List<SkillOwnershipConversionItem> items = repository.findProcessableItems(limit);
        int processed = 0;
        for (SkillOwnershipConversionItem preview : items) {
            if (self.getObject().convertItem(preview.getId())) {
                processed++;
            }
        }
        return processed;
    }

    /**
     * Converts one recorded item. Returns {@code true} when it reached a terminal state.
     *
     * <p>The Skill is locked before its state is read, so this serializes with handover completion
     * and with review decisions that read responsibility (REQ-DEP-10).
     */
    @Transactional
    public boolean convertItem(Long itemId) {
        Instant now = Instant.now(clock);
        SkillOwnershipConversionItem item = repository.findItemById(itemId).orElse(null);
        if (item == null || !isProcessable(item)) {
            return false;
        }

        SkillOwnershipConversion event = repository.findById(item.getConversionId()).orElse(null);
        String operatorId = event == null ? null : event.getOperatorId();
        Skill skill = skillRepository.findLockedById(item.getSkillId()).orElse(null);
        if (skill == null) {
            item.markSkippedChanged(now);
            repository.saveItem(item);
            closeEventIfFinished(item.getConversionId());
            return true;
        }

        // A later handover, governance assignment or conversion advanced the revision: this item
        // no longer describes the current responsibility, so it must not clear it (REQ-DEP-09).
        if (skill.getOwnershipRevision() != item.getOwnershipRevision()) {
            item.markSkippedChanged(now);
            repository.saveItem(item);
            auditLogService.record(operatorId, "SKILL_OWNERSHIP_CONVERSION_SKIPPED", "SKILL", skill.getId(),
                    null, null, null, AuditDetail.builder()
                            .put("conversionId", item.getConversionId())
                            .put("itemId", item.getId())
                            .put("reason", "OWNERSHIP_CHANGED")
                            .put("recordedRevision", item.getOwnershipRevision())
                            .put("currentRevision", skill.getOwnershipRevision())
                            .build());
            closeEventIfFinished(item.getConversionId());
            return true;
        }

        String beforeOwner = skill.getOwnerId();
        String beforeMaintainer = skill.getMaintainerId();
        boolean changed;
        if (item.getResponsibility() == SkillConversionResponsibility.OWNER) {
            changed = skill.isNamespaceOwned() || beforeOwner != null;
            if (changed) {
                // REQ-DEP-08: the Skill becomes namespace-owned with no maintainer; visibility and
                // status stay exactly as they were.
                skill.convertToNamespaceOwned();
            }
        } else {
            changed = beforeMaintainer != null;
            if (changed) {
                skill.clearMaintainer();
            }
        }

        if (!changed) {
            item.markSkippedChanged(now);
            repository.saveItem(item);
            closeEventIfFinished(item.getConversionId());
            return true;
        }

        skillRepository.save(skill);
        item.markDone(now);
        repository.saveItem(item);
        // REQ-DEP-08: the audit names the operator who removed the member and the removal event.
        auditLogService.record(operatorId, "SKILL_OWNERSHIP_CONVERTED", "SKILL", skill.getId(), null, null, null,
                AuditDetail.builder()
                        .put("conversionId", item.getConversionId())
                        .put("itemId", item.getId())
                        .put("namespaceId", item.getNamespaceId())
                        .put("responsibility", item.getResponsibility().name())
                        .put("fromOwnerId", beforeOwner)
                        .put("fromMaintainerId", beforeMaintainer)
                        .put("toOwnerId", skill.getOwnerId())
                        .put("toMaintainerId", skill.getMaintainerId())
                        .put("toOwnershipRevision", skill.getOwnershipRevision())
                        .build());
        publishResponsibilityChanged(skill, now);
        closeEventIfFinished(item.getConversionId());
        return true;
    }

    /**
     * Marks the removal event finished once no item of it still needs work, so the progress screen
     * stops listing conversions that are done (REQ-DEP-09). Runs inside the item's transaction, so
     * the count sees this item's new status.
     */
    private void closeEventIfFinished(Long conversionId) {
        if (repository.countPendingItems(conversionId) > 0) {
            return;
        }
        repository.findById(conversionId)
                .filter(event -> event.getStatus() == SkillConversionEventStatus.PENDING)
                .ifPresent(event -> {
                    event.setStatus(SkillConversionEventStatus.COMPLETED);
                    repository.save(event);
                });
    }

    /**
     * Whether a pending item still restricts the user it recorded (REQ-DEP-09).
     *
     * <p>The restriction is bound to the removal event and the responsibility it recorded: it holds
     * only while the item is pending and the Skill's revision still equals the recorded one.
     * Rejoining alone changes neither, so it does not restore the rights.
     */
    @Transactional(readOnly = true)
    public boolean isRestricted(Skill skill, String userId) {
        if (userId == null) {
            return false;
        }
        SkillConversionResponsibility responsibility = skill.isNamespaceOwned()
                ? SkillConversionResponsibility.MAINTAINER
                : SkillConversionResponsibility.OWNER;
        return repository.findPendingRestriction(skill.getId(), userId, responsibility)
                .filter(restriction -> restriction.ownershipRevision() == skill.getOwnershipRevision())
                .isPresent();
    }

    /**
     * Explicitly converts one historical Skill whose owner already left the namespace
     * (REQ-DEP-05). Nothing converts on upgrade; an operator has to ask for it, and the action is
     * audited with the real operator and the before/after responsibility.
     */
    @Transactional
    public void remediateDepartedSkill(Long skillId, String operatorId, String reason) {
        Instant now = Instant.now(clock);
        Skill skill = skillRepository.findLockedById(skillId)
                .orElseThrow(() -> new com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException(
                        "skill.not_found", skillId));
        if (skill.isNamespaceOwned() || skill.getOwnerId() == null) {
            throw new com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException(
                    "error.skill.remediation.notUserOwned", skillId);
        }
        String previousOwner = skill.getOwnerId();
        skill.convertToNamespaceOwned();
        skillRepository.save(skill);
        auditLogService.record(operatorId, "SKILL_OWNERSHIP_CONVERTED", "SKILL", skill.getId(), null, null, null,
                AuditDetail.builder()
                        .put("trigger", "HISTORICAL_REMEDIATION")
                        .put("skillId", skill.getId())
                        .put("namespaceId", skill.getNamespaceId())
                        .put("responsibility", SkillConversionResponsibility.OWNER.name())
                        .put("fromOwnerId", previousOwner)
                        .put("toOwnerId", skill.getOwnerId())
                        .put("toMaintainerId", skill.getMaintainerId())
                        .put("toOwnershipRevision", skill.getOwnershipRevision())
                        .put("reason", reason)
                        .build());
        publishResponsibilityChanged(skill, now);
    }

    /** Progress for one namespace screen: unfinished events, newest first. */
    @Transactional(readOnly = true)
    public List<SkillOwnershipConversion> unfinishedEvents(Long namespaceId, int limit) {
        return repository.findUnfinishedByNamespace(namespaceId,
                org.springframework.data.domain.PageRequest.of(0, limit)).getContent();
    }

    private boolean isProcessable(SkillOwnershipConversionItem item) {
        return item.getStatus() == SkillConversionItemStatus.PENDING
                || item.getStatus() == SkillConversionItemStatus.FAILED;
    }

    private void publishResponsibilityChanged(Skill skill, Instant now) {
        // REQ-DEP-03: the change removes automatic-approval eligibility itself instead of relying
        // on a later revision comparison, so the task is already queued for a human.
        autoPublicationHandoff.handOffSkill(skill.getId());
        eventPublisher.publishEvent(new SkillResponsibilityChangedEvent(
                skill.getId(), skill.getNamespaceId(), skill.getOwnerId(), skill.getMaintainerId(), now));
    }
}
