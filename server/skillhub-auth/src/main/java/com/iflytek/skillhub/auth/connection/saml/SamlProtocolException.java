package com.iflytek.skillhub.auth.connection.saml;

/** Reasons can be recorded without exposing untrusted XML, identity data or key material. */
public final class SamlProtocolException extends RuntimeException {
    public enum Reason {
        INVALID_METADATA, INVALID_ENDPOINT, INVALID_CERTIFICATE, INVALID_SIGNING_KEY, INVALID_RESPONSE, INVALID_SUBJECT
    }

    private final Reason reason;

    SamlProtocolException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
