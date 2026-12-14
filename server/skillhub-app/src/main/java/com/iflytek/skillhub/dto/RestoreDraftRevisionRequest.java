package com.iflytek.skillhub.dto;

/** Optional optimistic concurrency guard when restoring a historical draft revision. */
public record RestoreDraftRevisionRequest(
        Integer expectedRevision
) {
}
