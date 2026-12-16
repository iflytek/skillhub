package com.iflytek.skillhub.auth.connection.workplace;

import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import java.net.URI;
import java.util.Optional;
import java.util.regex.Pattern;

/** The exact public callback is part of the tested revision. Only the deployment supplies it. */
public record WorkplaceConfiguration(Workplace provider, String corpId, String appId, String callbackUri) {
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_-]{1,128}");

    public WorkplaceConfiguration {
        if (provider == null || !ID.matcher(corpId).matches() || !ID.matcher(appId).matches()
                || provider == Workplace.WECOM && !appId.matches("[1-9][0-9]{0,17}")) {
            throw new IllegalArgumentException("Invalid internal application identity");
        }
    }

    public ExternalIdentityCoordinate coordinate(String organizationId, String connectionId, String subject) {
        return new ExternalIdentityCoordinate(Optional.of(organizationId), connectionId,
                URI.create(provider.origin() + "/corporations/" + corpId + "/apps/" + appId),
                new SubjectRef(provider.type(), validateSubject(subject)));
    }

    public String validateSubject(String value) {
        if (value == null || value.isBlank() || value.length() > 128 || value.codePoints().anyMatch(c ->
                Character.isISOControl(c) || Character.isWhitespace(c) || Character.getType(c) == Character.FORMAT
                        || Character.getType(c) == Character.SURROGATE)) {
            throw new IllegalArgumentException("Invalid internal member identifier");
        }
        if (provider == Workplace.WECOM) {
            if (value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 64) {
                throw new IllegalArgumentException("Invalid WeCom user ID");
            }
            return value.toLowerCase(java.util.Locale.ROOT);
        }
        return value;
    }
}
