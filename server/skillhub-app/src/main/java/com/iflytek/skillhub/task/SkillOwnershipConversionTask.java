package com.iflytek.skillhub.task;

import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Converts the responsibilities recorded by member removals in bounded batches (REQ-DEP-09).
 *
 * <p>The removal transaction only registers items, so this worker is where the actual conversion
 * happens. It is safe to run late, to run twice, and to skip a batch: each item is idempotent by
 * status and compares the recorded ownership revision before touching a Skill. While the switch is
 * off nothing is converted, but pending items still restrict the recorded responsibilities, so the
 * removed user cannot regain rights by waiting.
 */
@Component
public class SkillOwnershipConversionTask {

    private static final Logger log = LoggerFactory.getLogger(SkillOwnershipConversionTask.class);

    private final SkillOwnershipConversionService conversionService;
    private final boolean enabled;
    private final int batchSize;

    public SkillOwnershipConversionTask(SkillOwnershipConversionService conversionService,
                                        @Value("${skillhub.ownership-conversion.enabled:false}") boolean enabled,
                                        @Value("${skillhub.ownership-conversion.batch-size:50}") int batchSize) {
        this.conversionService = conversionService;
        this.enabled = enabled;
        this.batchSize = batchSize;
    }

    @Scheduled(initialDelayString = "${skillhub.ownership-conversion.initial-delay-ms:30000}",
            fixedDelayString = "${skillhub.ownership-conversion.interval-ms:60000}")
    public void convertPending() {
        if (!enabled) {
            return;
        }
        int converted = conversionService.convertBatch(Math.max(batchSize, 1));
        if (converted > 0) {
            log.info("Processed {} recorded skill ownership conversions", converted);
        }
    }
}
