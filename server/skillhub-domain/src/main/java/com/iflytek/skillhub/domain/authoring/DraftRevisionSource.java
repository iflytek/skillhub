package com.iflytek.skillhub.domain.authoring;

/** Origin of a persisted draft revision snapshot. */
public enum DraftRevisionSource {
    CREATE,
    EDIT,
    DELETE_FILE,
    PATCH,
    RESTORE,
    BACKFILL
}
