package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.domain.authoring.service.DraftRevisionService;
import java.util.List;

/** Structured file diff between two persisted draft revisions. */
public record DraftRevisionDiffResponse(
        Long draftId,
        int fromRevision,
        int toRevision,
        List<FileDiffEntryResponse> changes
) {

    public record FileDiffEntryResponse(
            String filePath,
            String changeType,
            String fromSha256,
            String toSha256,
            Long fromSize,
            Long toSize,
            String fromContent,
            String toContent,
            boolean binary,
            boolean truncated
    ) {
        public static FileDiffEntryResponse from(DraftRevisionService.FileDiffEntry entry) {
            return new FileDiffEntryResponse(
                    entry.filePath(),
                    entry.changeType().name(),
                    entry.fromSha256(),
                    entry.toSha256(),
                    entry.fromSize(),
                    entry.toSize(),
                    entry.fromContent(),
                    entry.toContent(),
                    entry.binary(),
                    entry.truncated());
        }
    }

    public static DraftRevisionDiffResponse from(DraftRevisionService.RevisionDiff diff) {
        return new DraftRevisionDiffResponse(
                diff.draftId(),
                diff.fromRevision(),
                diff.toRevision(),
                diff.changes().stream().map(FileDiffEntryResponse::from).toList());
    }
}
