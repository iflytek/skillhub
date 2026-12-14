package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.domain.authoring.DraftRevision;
import java.time.Instant;

/** Metadata summary for one persisted draft revision snapshot. */
public record DraftRevisionResponse(
        Integer revision,
        String contentDigest,
        Integer fileCount,
        Long totalSize,
        String source,
        Integer restoredFromRevision,
        String createdBy,
        Instant createdAt
) {

    public static DraftRevisionResponse from(DraftRevision revision) {
        return new DraftRevisionResponse(
                revision.getRevision(),
                revision.getContentDigest(),
                revision.getFileCount(),
                revision.getTotalSize(),
                revision.getSource().name(),
                revision.getRestoredFromRevision(),
                revision.getCreatedBy(),
                revision.getCreatedAt());
    }
}
