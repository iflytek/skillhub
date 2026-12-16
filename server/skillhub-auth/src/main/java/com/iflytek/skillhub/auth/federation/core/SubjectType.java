package com.iflytek.skillhub.auth.federation.core;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.Objects;
import java.util.regex.Pattern;

/** Stable, adapter-supplied classification for an external subject identifier. */
public record SubjectType(String value) {

    private static final Pattern VALUE_PATTERN = Pattern.compile("[a-z][a-z0-9._-]{0,63}");

    public static final SubjectType OIDC = new SubjectType("oidc");
    public static final SubjectType CAS = new SubjectType("cas");
    public static final SubjectType SAML = new SubjectType("saml");
    public static final SubjectType GATEWAY = new SubjectType("gateway");
    public static final SubjectType FEISHU = new SubjectType("feishu");
    public static final SubjectType DINGTALK = new SubjectType("dingtalk");
    public static final SubjectType WECOM = new SubjectType("wecom");

    @JsonIgnore
    public boolean isWorkplace() {
        return DINGTALK.equals(this) || WECOM.equals(this);
    }

    public SubjectType {
        Objects.requireNonNull(value, "subject type must not be null");
        value = value.trim();
        if (!VALUE_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("subject type must be a normalized stable key");
        }
    }
}
