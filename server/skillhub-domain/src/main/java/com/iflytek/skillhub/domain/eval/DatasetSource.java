package com.iflytek.skillhub.domain.eval;

import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.util.Locale;

/**
 * Origin of an evaluation dataset. Persisted values remain {@code USER_PROVIDED} and
 * {@code MODEL_GENERATED}, while UI and external contracts display {@code custom} and {@code auto}.
 */
public enum DatasetSource {
    USER_PROVIDED("custom"),
    MODEL_GENERATED("auto");

    private final String displayType;

    DatasetSource(String displayType) {
        this.displayType = displayType;
    }

    public String displayType() {
        return displayType;
    }

    public static DatasetSource fromDisplayType(String value) {
        if (value == null || value.isBlank()) {
            throw new DomainBadRequestException("error.eval.dataset.invalidSource", value);
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        for (DatasetSource source : values()) {
            if (source.displayType.equals(normalized) || source.name().equalsIgnoreCase(normalized)) {
                return source;
            }
        }
        throw new DomainBadRequestException("error.eval.dataset.invalidSource", value);
    }
}
