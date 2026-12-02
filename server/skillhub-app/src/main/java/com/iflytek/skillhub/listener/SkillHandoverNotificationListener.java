package com.iflytek.skillhub.listener;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.event.SkillHandoverDecidedEvent;
import com.iflytek.skillhub.domain.event.SkillHandoverRequestedEvent;
import com.iflytek.skillhub.domain.user.UserAccount;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.notification.domain.NotificationCategory;
import com.iflytek.skillhub.notification.service.NotificationService;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Handover notifications run after the transaction commits (REQ-HO-07): the recipient hears about a
 * new request, the initiator about every outcome, and the previous responsible user about a
 * completed transfer. Email delivery is optional through the existing notification pipeline.
 */
@Component
public class SkillHandoverNotificationListener {

    private final NotificationService notificationService;
    private final UserAccountRepository userAccountRepository;
    private final ObjectMapper objectMapper;

    public SkillHandoverNotificationListener(NotificationService notificationService,
                                             UserAccountRepository userAccountRepository,
                                             ObjectMapper objectMapper) {
        this.notificationService = notificationService;
        this.userAccountRepository = userAccountRepository;
        this.objectMapper = objectMapper;
    }

    @Async("skillhubEventExecutor")
    @TransactionalEventListener
    public void onRequested(SkillHandoverRequestedEvent event) {
        if (!active(event.recipientId())) {
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("skillId", event.skillId());
        body.put("kind", event.kind().name());
        body.put("initiatorId", event.initiatorId());
        notificationService.create(event.recipientId(), NotificationCategory.OWNERSHIP,
                "SKILL_HANDOVER_REQUESTED", "Skill handover requested", toJson(body),
                "SKILL_HANDOVER_REQUEST", event.requestId(),
                event.requestId() + ":REQUESTED", event.occurredAt());
    }

    @Async("skillhubEventExecutor")
    @TransactionalEventListener
    public void onDecided(SkillHandoverDecidedEvent event) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("skillId", event.skillId());
        body.put("kind", event.kind().name());
        body.put("status", event.status().name());
        body.put("previousResponsibleId", event.previousResponsibleId());
        String json = toJson(body);
        String eventType = "SKILL_HANDOVER_" + event.status().name();
        String eventId = event.requestId() + ":" + event.status().name();

        notifyOnce(event.initiatorId(), event.recipientId(), eventType, json, event);
        if (event.status() == com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus.ACCEPTED
                && event.previousResponsibleId() != null
                && !event.previousResponsibleId().equals(event.initiatorId())) {
            notifyOnce(event.previousResponsibleId(), event.recipientId(), eventType, json, event);
        }
    }

    private void notifyOnce(String recipientId, String recipient, String eventType, String json,
                            SkillHandoverDecidedEvent event) {
        if (recipientId == null || recipientId.equals(recipient) || !active(recipientId)) {
            return;
        }
        notificationService.create(recipientId, NotificationCategory.OWNERSHIP, eventType,
                "Skill handover " + event.status().name().toLowerCase(), json,
                "SKILL_HANDOVER_REQUEST", event.requestId(),
                event.requestId() + ":" + event.status().name() + ":" + recipientId, event.occurredAt());
    }

    private boolean active(String userId) {
        return userId != null && userAccountRepository.findById(userId)
                .map(UserAccount::isActive)
                .orElse(false);
    }

    private String toJson(Map<String, Object> body) {
        try {
            return objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }
}
