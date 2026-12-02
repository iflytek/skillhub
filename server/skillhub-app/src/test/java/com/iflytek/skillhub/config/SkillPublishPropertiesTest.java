package com.iflytek.skillhub.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class SkillPublishPropertiesTest {

    @Test
    void overviewMaxLengthDefaultsToTwentyThousand() {
        assertEquals(20_000, new SkillPublishProperties().getOverviewMaxLength());
    }

    @Test
    void overviewMaxLengthAcceptsTheInclusiveRange() {
        SkillPublishProperties properties = new SkillPublishProperties();
        properties.setOverviewMaxLength(1);
        assertEquals(1, properties.getOverviewMaxLength());
        properties.setOverviewMaxLength(SkillPublishProperties.MAX_OVERVIEW_LENGTH_CEILING);
        assertEquals(SkillPublishProperties.MAX_OVERVIEW_LENGTH_CEILING, properties.getOverviewMaxLength());
    }

    @Test
    void overviewMaxLengthRejectsOutOfRange() {
        SkillPublishProperties properties = new SkillPublishProperties();
        assertThrows(IllegalArgumentException.class, () -> properties.setOverviewMaxLength(0));
        assertThrows(IllegalArgumentException.class,
                () -> properties.setOverviewMaxLength(SkillPublishProperties.MAX_OVERVIEW_LENGTH_CEILING + 1));
    }
}
