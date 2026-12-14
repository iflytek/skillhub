package com.iflytek.skillhub.domain.authoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.domain.authoring.FilePatch;
import com.iflytek.skillhub.domain.authoring.FixSuggestion;
import com.iflytek.skillhub.domain.authoring.SkillDraft;
import com.iflytek.skillhub.domain.authoring.SkillDraftRepository;
import com.iflytek.skillhub.domain.authoring.validation.FindingSeverity;
import com.iflytek.skillhub.domain.authoring.validation.FindingStatus;
import com.iflytek.skillhub.domain.authoring.validation.ValidationFinding;
import com.iflytek.skillhub.domain.authoring.validation.ValidationFindingRepository;
import com.iflytek.skillhub.domain.authoring.validation.ValidationLayer;
import com.iflytek.skillhub.domain.authoring.validation.ValidationRun;
import com.iflytek.skillhub.domain.authoring.validation.ValidationRunRepository;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FindingFixServiceTest {

    private ValidationFindingRepository findingRepository;
    private ValidationRunRepository runRepository;
    private SkillDraftRepository draftRepository;
    private SkillDraftService draftService;
    private FindingFixService service;

    @BeforeEach
    void setUp() {
        findingRepository = mock(ValidationFindingRepository.class);
        runRepository = mock(ValidationRunRepository.class);
        draftRepository = mock(SkillDraftRepository.class);
        draftService = mock(SkillDraftService.class);
        service = new FindingFixService(findingRepository, runRepository, draftRepository, draftService);
    }

    @Test
    void applyFixAppliesPatchesAndMarksFindingApplied() throws Exception {
        SkillDraft draft = draft(10L, "owner-1", 1);
        SkillDraft updatedDraft = draft(10L, "owner-1", 2);
        ValidationRun run = run(20L, 10L);
        FixSuggestion suggestion = new FixSuggestion("Add description", List.of(
                new FilePatch("SKILL.md", "oldsha", "old", "new")));
        ValidationFinding finding = finding(30L, 20L, suggestion);

        when(findingRepository.findById(30L)).thenReturn(Optional.of(finding));
        when(runRepository.findById(20L)).thenReturn(Optional.of(run));
        when(draftRepository.findById(10L)).thenReturn(Optional.of(draft));
        when(draftService.applyPatch(eq(10L), eq("owner-1"), eq(suggestion.safePatches()), eq(null), eq(null)))
                .thenReturn(updatedDraft);
        when(findingRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        FindingFixService.FixOutcome outcome = service.applyFix(20L, 30L, "owner-1", null);

        assertThat(outcome.draft().getRevision()).isEqualTo(2);
        assertThat(outcome.finding().getStatus()).isEqualTo(FindingStatus.APPLIED);
        assertThat(outcome.finding().getAppliedRevision()).isEqualTo(2);
        verify(findingRepository).save(finding);
    }

    @Test
    void applyFixRejectsMismatchedRunId() throws Exception {
        ValidationFinding finding = finding(30L, 20L, new FixSuggestion("Fix", List.of()));
        when(findingRepository.findById(30L)).thenReturn(Optional.of(finding));

        assertThatThrownBy(() -> service.applyFix(999L, 30L, "owner-1", null))
                .isInstanceOf(DomainNotFoundException.class);
    }

    @Test
    void applyFixRejectsFindingWithoutSuggestionOrAlreadyApplied() throws Exception {
        SkillDraft draft = draft(10L, "owner-1", 1);
        ValidationRun run = run(20L, 10L);
        ValidationFinding noSuggestion = finding(31L, 20L, null);
        when(findingRepository.findById(31L)).thenReturn(Optional.of(noSuggestion));
        when(runRepository.findById(20L)).thenReturn(Optional.of(run));
        when(draftRepository.findById(10L)).thenReturn(Optional.of(draft));

        assertThatThrownBy(() -> service.applyFix(20L, 31L, "owner-1", null))
                .isInstanceOf(DomainBadRequestException.class);

        ValidationFinding alreadyApplied = finding(32L, 20L, new FixSuggestion("Fix", List.of(
                new FilePatch("SKILL.md", "oldsha", "old", "new"))));
        alreadyApplied.markApplied(2);
        when(findingRepository.findById(32L)).thenReturn(Optional.of(alreadyApplied));

        assertThatThrownBy(() -> service.applyFix(20L, 32L, "owner-1", null))
                .isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(() -> service.dismissFinding(20L, 32L, "owner-1", null))
                .isInstanceOf(DomainConflictException.class);
    }

    @Test
    void nonOwnerCannotApplyOrDismissFinding() throws Exception {
        SkillDraft draft = draft(10L, "owner-1", 1);
        ValidationRun run = run(20L, 10L);
        ValidationFinding finding = finding(30L, 20L, new FixSuggestion("Fix", List.of()));

        when(findingRepository.findById(30L)).thenReturn(Optional.of(finding));
        when(runRepository.findById(20L)).thenReturn(Optional.of(run));
        when(draftRepository.findById(10L)).thenReturn(Optional.of(draft));

        assertThatThrownBy(() -> service.applyFix(20L, 30L, "stranger", Set.of()))
                .isInstanceOf(DomainForbiddenException.class);
        assertThatThrownBy(() -> service.dismissFinding(20L, 30L, "stranger", Set.of()))
                .isInstanceOf(DomainForbiddenException.class);
    }

    @Test
    void dismissFindingMarksDismissed() throws Exception {
        SkillDraft draft = draft(10L, "owner-1", 1);
        ValidationRun run = run(20L, 10L);
        ValidationFinding finding = finding(30L, 20L, null);

        when(findingRepository.findById(30L)).thenReturn(Optional.of(finding));
        when(runRepository.findById(20L)).thenReturn(Optional.of(run));
        when(draftRepository.findById(10L)).thenReturn(Optional.of(draft));
        when(findingRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ValidationFinding dismissed = service.dismissFinding(20L, 30L, "owner-1", null);
        assertThat(dismissed.getStatus()).isEqualTo(FindingStatus.DISMISSED);
    }

    private static SkillDraft draft(Long id, String ownerId, int revision) throws Exception {
        SkillDraft draft = new SkillDraft(1L, ownerId, "demo", "req", "digest");
        setField(draft, "id", id);
        if (revision > 1) {
            draft.applyContentChange(revision, "digest-" + revision);
        }
        return draft;
    }

    private static ValidationRun run(Long id, Long draftId) throws Exception {
        ValidationRun run = new ValidationRun(draftId, 1, "owner-1");
        setField(run, "id", id);
        return run;
    }

    private static ValidationFinding finding(Long id, Long runId, FixSuggestion suggestion) throws Exception {
        ValidationFinding finding = new ValidationFinding(
                runId, ValidationLayer.STRUCTURE, "FRONTMATTER_FIELD_MISSING",
                FindingSeverity.ERROR, "SKILL.md", "line:1", "missing description", suggestion);
        setField(finding, "id", id);
        return finding;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
