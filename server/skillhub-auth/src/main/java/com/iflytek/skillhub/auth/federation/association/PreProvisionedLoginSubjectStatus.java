package com.iflytek.skillhub.auth.federation.association;

/** Lifecycle of an immutable pre-login correlation claim. */
enum PreProvisionedLoginSubjectStatus {
    ACTIVE,
    CONSUMED,
    REVOKED
}
