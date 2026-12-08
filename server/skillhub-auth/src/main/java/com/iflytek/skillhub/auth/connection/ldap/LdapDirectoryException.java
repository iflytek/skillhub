package com.iflytek.skillhub.auth.connection.ldap;

/** Safe failure classification for callers at the directory boundary. */
public final class LdapDirectoryException extends RuntimeException {
    public enum Reason {
        INVALID_CREDENTIALS,
        AMBIGUOUS_IDENTITY,
        INVALID_CONFIGURATION,
        UNAVAILABLE
    }

    private final Reason reason;

    public LdapDirectoryException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
