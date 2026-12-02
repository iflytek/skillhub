package com.iflytek.skillhub.domain.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.domain.event.ReviewSubmittedEvent;
import java.lang.reflect.Field;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

/**
 * A responsibility change must remove automatic eligibility itself (REQ-DEP-03) instead of leaving
 * the task eligible until a later scan compares revisions.
 */
class ReviewAutoPublicationHandoffTest {

    private static final Long SKILL_ID = 41L;
    private static final Long TASK_ID = 900L;

    private final ReviewTaskRepository repository = mock(ReviewTaskRepository.class);
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final ReviewAutoPublicationHandoff handoff =
            new ReviewAutoPublicationHandoff(repository, eventPublisher);

    @Test
    void handOffSkillCancelsPendingEligibleTasksAndAnnouncesThemOnce() throws Exception {
        ReviewTask task = eligibleTask();
        when(repository.findBySkillIdAndStatus(SKILL_ID, ReviewTaskStatus.PENDING)).thenReturn(List.of(task));
        when(repository.cancelPendingAutoPublication(TASK_ID)).thenReturn(1);
        when(repository.markPendingManualReviewNotified(TASK_ID)).thenReturn(1);

        assertEquals(1, handoff.handOffSkill(SKILL_ID));

        verify(repository).cancelPendingAutoPublication(TASK_ID);
        verify(eventPublisher).publishEvent(any(ReviewSubmittedEvent.class));
    }

    @Test
    void handOffSkillLeavesTasksThatCarryNoAutomaticEligibility() throws Exception {
        ReviewTask task = eligibleTask();
        task.cancelAutoPublication();
        when(repository.findBySkillIdAndStatus(SKILL_ID, ReviewTaskStatus.PENDING)).thenReturn(List.of(task));

        assertEquals(0, handoff.handOffSkill(SKILL_ID));

        verify(repository, never()).cancelPendingAutoPublication(TASK_ID);
        verify(eventPublisher, never()).publishEvent(any(ReviewSubmittedEvent.class));
    }

    private ReviewTask eligibleTask() throws Exception {
        ReviewTask task = new ReviewTask(12L, SKILL_ID, 13L, "1.0.0", "author");
        Field id = ReviewTask.class.getDeclaredField("id");
        id.setAccessible(true);
        id.set(task, TASK_ID);
        task.captureAutoPublicationEligibility(java.util.UUID.randomUUID(), true);
        return task;
    }
}
