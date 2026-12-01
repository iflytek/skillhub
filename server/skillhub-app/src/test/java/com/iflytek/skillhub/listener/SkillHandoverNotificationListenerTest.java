package com.iflytek.skillhub.listener;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.event.SkillHandoverDecidedEvent;
import com.iflytek.skillhub.domain.event.SkillHandoverRequestedEvent;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverKind;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.notification.domain.NotificationCategory;
import com.iflytek.skillhub.notification.service.NotificationService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SkillHandoverNotificationListenerTest {

    private final NotificationService notifications = mock(NotificationService.class);
    private final UserAccountRepository users = mock(UserAccountRepository.class);
    private final SkillHandoverNotificationListener listener =
            new SkillHandoverNotificationListener(notifications, users, new ObjectMapper());

    @Test
    void requestedNotifiesTheActiveRecipient() {
        active("recipient-1");

        listener.onRequested(new SkillHandoverRequestedEvent(5L, 10L, 20L,
                SkillHandoverKind.VOLUNTARY, "owner-1", "recipient-1", Instant.parse("2026-12-01T00:00:00Z")));

        verify(notifications).create(eq("recipient-1"), eq(NotificationCategory.OWNERSHIP),
                eq("SKILL_HANDOVER_REQUESTED"), anyString(), anyString(),
                eq("SKILL_HANDOVER_REQUEST"), eq(5L), eq("5:REQUESTED"), any());
    }

    @Test
    void acceptedNotifiesInitiatorAndPreviousResponsibleButSkipsTheRecipient() {
        active("owner-1");
        active("previous-1");

        listener.onDecided(new SkillHandoverDecidedEvent(5L, 10L, 20L, SkillHandoverKind.GOVERNANCE,
                SkillHandoverStatus.ACCEPTED, "owner-1", "recipient-1", "previous-1",
                Instant.parse("2026-12-01T00:00:00Z")));

        verify(notifications).create(eq("owner-1"), eq(NotificationCategory.OWNERSHIP),
                eq("SKILL_HANDOVER_ACCEPTED"), anyString(), anyString(),
                eq("SKILL_HANDOVER_REQUEST"), eq(5L), eq("5:ACCEPTED:owner-1"), any());
        verify(notifications).create(eq("previous-1"), eq(NotificationCategory.OWNERSHIP),
                eq("SKILL_HANDOVER_ACCEPTED"), anyString(), anyString(),
                eq("SKILL_HANDOVER_REQUEST"), eq(5L), eq("5:ACCEPTED:previous-1"), any());
        verify(notifications, never()).create(eq("recipient-1"), any(), anyString(), anyString(),
                anyString(), anyString(), any(), anyString(), any());
    }

    @Test
    void inactiveUsersAreSkipped() {
        when(users.findById("owner-1")).thenReturn(Optional.empty());

        listener.onDecided(new SkillHandoverDecidedEvent(5L, 10L, 20L, SkillHandoverKind.VOLUNTARY,
                SkillHandoverStatus.REJECTED, "owner-1", "recipient-1", null,
                Instant.parse("2026-12-01T00:00:00Z")));

        verifyNoInteractions(notifications);
    }

    private void active(String userId) {
        when(users.findById(userId)).thenReturn(Optional.of(new UserAccount(userId, userId, null, null)));
    }
}
