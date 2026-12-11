package com.iflytek.skillhub.search.postgres;

import com.iflytek.skillhub.domain.shared.exception.LocalizedDomainException;

/** Keep provider URLs, input text and replies out of the public error and logs. */
public class DiscoveryUnavailableException extends LocalizedDomainException {
    public DiscoveryUnavailableException() {
        super("error.discovery.unavailable");
    }

    @Override
    public int statusCode() {
        return 503;
    }
}
