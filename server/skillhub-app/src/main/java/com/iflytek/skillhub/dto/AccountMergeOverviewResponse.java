package com.iflytek.skillhub.dto;

import java.util.List;

/** The caller's own login identifiers and actionable requests. Never includes a peer's credentials. */
public record AccountMergeOverviewResponse(String userId, String displayName, List<String> identifiers,
                                           boolean restricted, List<OpenMergeRequest> requests) {
    public record OpenMergeRequest(long mergeRequestId, boolean primary, String otherUserId, boolean verified,
                                   String expiresAt, boolean restricted) {}
}
