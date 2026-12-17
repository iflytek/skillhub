package com.iflytek.skillhub.auth.connection.workplace;

import com.iflytek.skillhub.auth.federation.core.SubjectType;

public enum Workplace {
    DINGTALK(SubjectType.DINGTALK, "https://api.dingtalk.com"),
    WECOM(SubjectType.WECOM, "https://qyapi.weixin.qq.com");

    private final SubjectType type;
    private final String origin;

    Workplace(SubjectType type, String origin) {
        this.type = type;
        this.origin = origin;
    }

    public SubjectType type() { return type; }
    public String key() { return type.value(); }
    public String origin() { return origin; }
    public String providerPrefix() { return "enterprise-" + key() + ":"; }
    public String assurance() { return key() + ".internal_member"; }

    public static Workplace fromKey(String key) {
        return switch (key) {
            case "dingtalk" -> DINGTALK;
            case "wecom" -> WECOM;
            case null, default -> null;
        };
    }
}
