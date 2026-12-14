package com.iflytek.skillhub.domain.authoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.domain.authoring.SkillDraftRepository;
import com.iflytek.skillhub.domain.authoring.validation.FindingDraft;
import com.iflytek.skillhub.domain.authoring.validation.ValidationEvent;
import com.iflytek.skillhub.domain.authoring.validation.ValidationEventRepository;
import com.iflytek.skillhub.domain.authoring.validation.ValidationEventType;
import com.iflytek.skillhub.domain.authoring.validation.ValidationFinding;
import com.iflytek.skillhub.domain.authoring.validation.ValidationFindingRepository;
import com.iflytek.skillhub.domain.authoring.validation.ValidationLayer;
import com.iflytek.skillhub.domain.authoring.validation.ValidationRun;
import com.iflytek.skillhub.domain.authoring.validation.ValidationRunRepository;
import com.iflytek.skillhub.domain.authoring.validation.ValidationRunStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ValidationRunServiceRedactionTest {

    @Test
    void appendEventAndRecordFindingSanitizeBeforePersistence() {
        ValidationRunRepository runRepository = mock(ValidationRunRepository.class);
        ValidationEventRepository eventRepository = mock(ValidationEventRepository.class);
        ValidationFindingRepository findingRepository = mock(ValidationFindingRepository.class);
        SkillDraftRepository draftRepository = mock(SkillDraftRepository.class);
        Clock clock = Clock.fixed(Instant.parse("2026-12-14T00:00:00Z"), ZoneOffset.UTC);

        ValidationRunService service = new ValidationRunService(
                runRepository, eventRepository, findingRepository, draftRepository, clock);

        ValidationRun run = new ValidationRun(10L, 1, "author-1");
        when(runRepository.findByIdForUpdate(42L)).thenReturn(Optional.of(run));
        when(eventRepository.findMaxSeqByRunId(42L)).thenReturn(Optional.empty());
        when(eventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(findingRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(runRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ValidationEvent savedEvent = service.appendEvent(42L, ValidationEventType.LOG, "BEHAVIOR",
                Map.of("authorization", "Bearer secret-1234567890",
                        "stdout", "connected with sk-live-1234567890abcdef1234"));

        assertThat(savedEvent.getPayload())
                .containsEntry("authorization", AuthoringEventRedactor.REDACTED);
        assertThat(String.valueOf(savedEvent.getPayload().get("stdout")))
                .doesNotContain("sk-live-1234567890abcdef1234")
                .contains(AuthoringEventRedactor.REDACTED);

        ValidationFinding savedFinding = service.recordFinding(42L, FindingDraft.error(
                ValidationLayer.CONFIG, "ENDPOINT_ERROR",
                "Failed to connect to https://admin:topsecret@mcp.local/sse"));

        assertThat(savedFinding.getMessage())
                .doesNotContain("topsecret")
                .contains("https://[REDACTED]@mcp.local/sse");

        service.settleIfActive(42L, ValidationRunStatus.FAILED, 1, 0,
                Map.of("error", "API_KEY=secret-value-999"));
        ArgumentCaptor<ValidationRun> runCaptor = ArgumentCaptor.forClass(ValidationRun.class);
        verify(runRepository).save(runCaptor.capture());
        assertThat(String.valueOf(runCaptor.getValue().getSummary().get("error")))
                .doesNotContain("secret-value-999")
                .contains("API_KEY=[REDACTED]");
    }
}
