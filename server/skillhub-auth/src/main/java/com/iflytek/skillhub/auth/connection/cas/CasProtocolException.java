package com.iflytek.skillhub.auth.connection.cas;

/** Safe failure classification for CAS operations. */
public final class CasProtocolException extends RuntimeException {
    public enum Reason {
        INVALID_CONFIGURATION,
        INVALID_TICKET,
        INVALID_SERVICE,
        INVALID_RESPONSE,
        INVALID_SUBJECT,
        TIMEOUT,
        TLS_VALIDATION_FAILED,
        UNAVAILABLE
    }

    private final Reason reason;

    public CasProtocolException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
