package com.iflytek.skillhub.domain.eval;

/**
 * Lifecycle status of an evaluation dataset. Once {@link #FROZEN}, its snapshot URI
 * is immutable so repeated evaluation runs remain reproducible.
 */
public enum DatasetStatus {
    DRAFT,
    VALIDATED,
    FROZEN;

    public boolean isFrozen() {
        return this == FROZEN;
    }
}
