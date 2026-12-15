package com.iflytek.skillhub.auth.connection.ldap;

/** Safe failure classification for callers at the directory boundary. */
public final class LdapDirectoryException extends RuntimeException {
    public enum Reason {
        INVALID_CREDENTIALS,
        AMBIGUOUS_IDENTITY,
        INVALID_CONFIGURATION,
        UNAVAILABLE
    }

    enum Diagnostic {
        LDAP_TARGET,
        LDAP_TLS,
        LDAP_SERVICE_BIND,
        LDAP_BASE,
        LDAP_NOT_FOUND,
        LDAP_MULTIPLE,
        LDAP_INVALID_USER,
        LDAP_INVALID_SUBJECT,
        LDAP_UNAVAILABLE
    }

    private final Reason reason;
    private final Diagnostic diagnostic;

    public LdapDirectoryException(Reason reason) {
        this(reason, switch (reason) {
            case INVALID_CONFIGURATION -> Diagnostic.LDAP_TARGET;
            case INVALID_CREDENTIALS -> Diagnostic.LDAP_INVALID_USER;
            case AMBIGUOUS_IDENTITY -> Diagnostic.LDAP_MULTIPLE;
            case UNAVAILABLE -> Diagnostic.LDAP_UNAVAILABLE;
        });
    }

    LdapDirectoryException(Reason reason, Diagnostic diagnostic) {
        super(reason.name());
        this.reason = reason;
        this.diagnostic = diagnostic;
    }

    public Reason reason() {
        return reason;
    }

    /** Safe stage or lookup outcome for restricted management checks only. */
    public String diagnosticCode() {
        return diagnostic.name();
    }
}
