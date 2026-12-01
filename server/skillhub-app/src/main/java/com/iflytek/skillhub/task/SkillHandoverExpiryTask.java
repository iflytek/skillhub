package com.iflytek.skillhub.task;

import com.iflytek.skillhub.domain.skill.handover.SkillHandoverService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Marks overdue handover requests EXPIRED (REQ-HO-10). Acting on a request already enforces
 * expiry, so this sweep only frees Skills and notifies initiators that nothing is waiting.
 */
@Component
public class SkillHandoverExpiryTask {

    private static final Logger log = LoggerFactory.getLogger(SkillHandoverExpiryTask.class);
    private static final int BATCH_SIZE = 100;

    private final SkillHandoverService handoverService;

    public SkillHandoverExpiryTask(SkillHandoverService handoverService) {
        this.handoverService = handoverService;
    }

    @Scheduled(initialDelayString = "${skillhub.handover.expiry-initial-delay-ms:60000}",
            fixedDelayString = "${skillhub.handover.expiry-interval-ms:3600000}")
    public void expireOverdueRequests() {
        int expired = handoverService.expireDue(BATCH_SIZE);
        if (expired > 0) {
            log.info("Expired {} overdue skill handover requests", expired);
        }
    }
}
