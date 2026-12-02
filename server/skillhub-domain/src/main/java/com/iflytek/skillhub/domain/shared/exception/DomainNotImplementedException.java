package com.iflytek.skillhub.domain.shared.exception;

/**
 * Domain exception used when a capability is recognized but intentionally not
 * implemented (HTTP 501). Used for legacy compatibility endpoints that exist
 * to keep the contract stable but are no longer served by a real
 * implementation.
 */
public class DomainNotImplementedException extends LocalizedDomainException {

    public DomainNotImplementedException(String messageCode, Object... messageArgs) {
        super(messageCode, messageArgs);
    }

    @Override
    public int statusCode() {
        return 501;
    }
}