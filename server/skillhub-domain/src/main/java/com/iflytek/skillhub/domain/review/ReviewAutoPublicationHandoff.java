package com.iflytek.skillhub.domain.review;

import com.iflytek.skillhub.domain.event.ReviewSubmittedEvent;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * Returns review tasks that lost team-only automatic publication eligibility to the normal queue.
 *
 * <p>Cancellation is irreversible and is written with conditional updates rather than by mutating a
 * managed task, so it neither bumps the review optimistic version nor races a human decision. The
 * existing {@link ReviewSubmittedEvent} is emitted only by the transaction that first flips the
 * notification marker, which keeps fallback notification to exactly once per task.
 */
@Service
public class ReviewAutoPublicationHandoff {

    private final ReviewTaskRepository reviewTaskRepository;
    private final ApplicationEventPublisher eventPublisher;

    public ReviewAutoPublicationHandoff(ReviewTaskRepository reviewTaskRepository,
                                        ApplicationEventPublisher eventPublisher) {
        this.reviewTaskRepository = reviewTaskRepository;
        this.eventPublisher = eventPublisher;
    }

    /**
     * Cancels every pending eligible task submitted by a member in one namespace. Callers must hold
     * the namespace row lock so this serializes with automatic approval.
     */
    public int handOffMember(Long namespaceId, String userId) {
        List<ReviewTask> pending = reviewTaskRepository.findByNamespaceIdAndSubmittedByAndStatus(
                namespaceId, userId, ReviewTaskStatus.PENDING);
        int handedOff = 0;
        for (ReviewTask task : pending) {
            if (task.getAutoPublicationGrantId() != null && !task.isAutoPublicationCancelled()) {
                handOff(task);
                handedOff++;
            }
        }
        return handedOff;
    }

    /**
     * Cancels every pending eligible task of one Skill after its responsibility changed through
     * handover or conversion (REQ-DEP-03). Callers must hold the Skill row lock so this serializes
     * with automatic approval, which locks the same row before it reads responsibility.
     */
    public int handOffSkill(Long skillId) {
        List<ReviewTask> pending = reviewTaskRepository.findBySkillIdAndStatus(skillId, ReviewTaskStatus.PENDING);
        int handedOff = 0;
        for (ReviewTask task : pending) {
            if (task.getAutoPublicationGrantId() != null && !task.isAutoPublicationCancelled()) {
                handOff(task);
                handedOff++;
            }
        }
        return handedOff;
    }

    /**
     * Cancels every pending GitHub-sync task that captured one source trust grant. Callers must hold
     * the source binding row lock so this serializes with automatic approval.
     */
    public int handOffSource(UUID grantId) {
        if (grantId == null) {
            return 0;
        }
        List<ReviewTask> pending = reviewTaskRepository.findByOriginTypeAndAutoPublicationGrantIdAndStatus(
                ReviewOriginType.GITHUB_SYNC, grantId, ReviewTaskStatus.PENDING);
        int handedOff = 0;
        for (ReviewTask task : pending) {
            if (task.getAutoPublicationGrantId() != null && !task.isAutoPublicationCancelled()) {
                handOff(task);
                handedOff++;
            }
        }
        return handedOff;
    }

    /** Cancels one task's automatic eligibility and announces it to normal reviewers once. */
    public void handOff(ReviewTask task) {
        reviewTaskRepository.cancelPendingAutoPublication(task.getId());
        if (reviewTaskRepository.markPendingManualReviewNotified(task.getId()) == 1) {
            eventPublisher.publishEvent(new ReviewSubmittedEvent(
                    task.getId(),
                    task.getSkillId(),
                    task.getSkillVersionId(),
                    task.getSubmittedBy(),
                    task.getNamespaceId()));
        }
    }
}
