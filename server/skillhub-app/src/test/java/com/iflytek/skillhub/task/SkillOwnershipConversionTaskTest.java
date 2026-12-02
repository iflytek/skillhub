package com.iflytek.skillhub.task;

import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The conversion switch is the supported rollback (design.md "Rollout and rollback boundary").
 *
 * <p>With it off nothing is converted, so an operator can stop conversions on the current binaries.
 * The restriction itself lives in the resolver and in the My Skills query, not in this worker, so
 * turning the switch off never restores a removed user's access.
 */
@ExtendWith(MockitoExtension.class)
class SkillOwnershipConversionTaskTest {

    @Mock
    private SkillOwnershipConversionService conversionService;

    @Test
    void switchedOffConvertsNothing() {
        new SkillOwnershipConversionTask(conversionService, false, 50).convertPending();

        verifyNoInteractions(conversionService);
    }

    @Test
    void switchedOnConvertsOneBoundedBatch() {
        when(conversionService.convertBatch(50)).thenReturn(3);

        new SkillOwnershipConversionTask(conversionService, true, 50).convertPending();

        verify(conversionService).convertBatch(50);
    }

    @Test
    void nonPositiveBatchSizeStillAsksForOne() {
        when(conversionService.convertBatch(1)).thenReturn(0);

        new SkillOwnershipConversionTask(conversionService, true, 0).convertPending();

        verify(conversionService).convertBatch(1);
    }
}
