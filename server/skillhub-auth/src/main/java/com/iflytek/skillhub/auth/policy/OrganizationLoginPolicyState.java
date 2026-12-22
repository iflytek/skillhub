package com.iflytek.skillhub.auth.policy;

/** Effective organization enterprise-login policy state. */
public enum OrganizationLoginPolicyState {
    OPTIONAL,
    REQUIRED,
    SUSPENDED,
    EMERGENCY_SUSPENDED
}
