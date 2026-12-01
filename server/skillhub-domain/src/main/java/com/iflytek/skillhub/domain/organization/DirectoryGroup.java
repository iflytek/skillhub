package com.iflytek.skillhub.domain.organization;

import java.time.Instant;

/** Group facts owned by one Directory Connection. */
public record DirectoryGroup(
        String id, String externalId, String displayName, long revision,
        Instant createdAt, Instant updatedAt, boolean deleted
) {}
