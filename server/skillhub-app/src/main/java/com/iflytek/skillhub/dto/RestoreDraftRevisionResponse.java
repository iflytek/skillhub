package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.domain.authoring.service.SkillDraftService;

/** Outcome of restoring a draft to an earlier persisted revision. */
public record RestoreDraftRevisionResponse(
        DraftResponse draft,
        int restoredFromRevision,
        boolean revisionAdvanced
) {

    public static RestoreDraftRevisionResponse from(SkillDraftService.RestoreRevisionOutcome outcome) {
        return new RestoreDraftRevisionResponse(
                DraftResponse.from(outcome.draft()),
                outcome.restoredFromRevision(),
                outcome.revisionAdvanced());
    }
}
