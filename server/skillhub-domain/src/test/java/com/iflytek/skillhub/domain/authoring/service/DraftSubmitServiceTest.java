package com.iflytek.skillhub.domain.authoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.domain.authoring.SkillDraft;
import com.iflytek.skillhub.domain.authoring.SkillDraftRepository;
import com.iflytek.skillhub.domain.authoring.validation.ValidationRun;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.domain.skill.service.SkillPublishService;
import com.iflytek.skillhub.domain.skill.validation.PackageEntry;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DraftSubmitServiceTest {

    private SkillDraftRepository draftRepository;
    private SkillDraftService draftService;
    private ValidationRunService runService;
    private SkillPublishService publishService;
    private Clock clock;
    private DraftSubmitService service;

    @BeforeEach
    void setUp() {
        draftRepository = mock(SkillDraftRepository.class);
        draftService = mock(SkillDraftService.class);
        runService = mock(ValidationRunService.class);
        publishService = mock(SkillPublishService.class);
        clock = Clock.fixed(Instant.parse("2026-12-14T00:00:00Z"), ZoneOffset.UTC);
        service = new DraftSubmitService(draftRepository, draftService, runService, publishService, clock);
    }

    @Test
    void submitPublishesValidatedDraftAndRecordsCoordinates() throws Exception {
        SkillDraft draft = draft(10L, "owner-1");
        ValidationRun passingRun = new ValidationRun(10L, 1, "owner-1");
        setField(passingRun, "id", 77L);
        List<PackageEntry> entries = List.of(
                new PackageEntry("SKILL.md", "body".getBytes(StandardCharsets.UTF_8), 4, "text/markdown"));
        SkillVersion version = new SkillVersion(500L, "1.0.0", "owner-1");
        setField(version, "id", 501L);
        SkillPublishService.PublishResult publishResult =
                new SkillPublishService.PublishResult(500L, "demo-skill", version, true);

        when(draftRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(draft));
        when(runService.listRuns(10L)).thenReturn(List.of());
        when(runService.requirePassingRunForRevision(10L, 1)).thenReturn(passingRun);
        when(draftService.resolveNamespaceSlug(draft)).thenReturn("team-ns");
        when(draftService.materializeEntries(10L)).thenReturn(entries);
        when(publishService.publishFromEntries("team-ns", entries, "owner-1",
                SkillVisibility.PUBLIC, Set.of(), true)).thenReturn(publishResult);
        when(draftRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        DraftSubmitService.SubmitOutcome outcome = service.submit(
                10L, "owner-1", SkillVisibility.PUBLIC, Set.of());

        assertThat(outcome.skillId()).isEqualTo(500L);
        assertThat(outcome.versionId()).isEqualTo(501L);
        assertThat(outcome.slug()).isEqualTo("demo-skill");
        assertThat(outcome.version()).isEqualTo("1.0.0");
        assertThat(draft.getSubmittedSkillId()).isEqualTo(500L);
        assertThat(draft.getSubmittedVersionId()).isEqualTo(501L);
        assertThat(draft.getSubmittedAt()).isEqualTo(Instant.parse("2026-12-14T00:00:00Z"));
        verify(draftRepository).save(draft);
    }

    @Test
    void submitRejectsActiveValidationRun() throws Exception {
        SkillDraft draft = draft(10L, "owner-1");
        ValidationRun activeRun = new ValidationRun(10L, 1, "owner-1");
        when(draftRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(draft));
        when(runService.listRuns(10L)).thenReturn(List.of(activeRun));

        assertThatThrownBy(() -> service.submit(10L, "owner-1", SkillVisibility.PRIVATE, Set.of()))
                .isInstanceOf(DomainConflictException.class);
    }

    @Test
    void submitRejectsNonOwner() throws Exception {
        SkillDraft draft = draft(10L, "owner-1");
        when(draftRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(draft));

        assertThatThrownBy(() -> service.submit(10L, "stranger", SkillVisibility.PRIVATE, Set.of()))
                .isInstanceOf(DomainForbiddenException.class);
    }

    private static SkillDraft draft(Long id, String ownerId) throws Exception {
        SkillDraft draft = new SkillDraft(1L, ownerId, "demo", "req", "digest");
        setField(draft, "id", id);
        return draft;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
