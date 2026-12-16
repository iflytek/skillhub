package com.iflytek.skillhub.service.directory;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/** Only safe, fixed diagnostic codes cross the provider boundary. */
class DirectoryReadFailure extends RuntimeException {
    private final long retryAfterSeconds;

    DirectoryReadFailure(String code) {
        this(code, 0);
    }

    private DirectoryReadFailure(String code, long retryAfterSeconds) {
        super(code);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public String code() { return getMessage(); }
    long retryAfterSeconds() { return retryAfterSeconds; }
    boolean retryable() {
        return code().equals("RATE_LIMITED") || code().equals("UPSTREAM_UNAVAILABLE") || code().equals("STALE_PREVIEW");
    }

    static DirectoryReadFailure temporary(int status, String retryAfter) {
        long delay = 0;
        if (retryAfter != null) {
            try {
                delay = Long.parseLong(retryAfter);
            } catch (NumberFormatException ignored) {
                try {
                    delay = ZonedDateTime.parse(retryAfter, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond()
                            - Instant.now().getEpochSecond();
                } catch (DateTimeParseException invalidDate) {
                    // Fall back to local exponential backoff for an invalid Retry-After header.
                }
            }
        }
        return new DirectoryReadFailure(status == 429 ? "RATE_LIMITED" : "UPSTREAM_UNAVAILABLE", delay);
    }
}
