package com.iflytek.skillhub.auth.oauth;

import java.util.Map;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;

/**
 * Normalized identity claims extracted from an OAuth provider before local account decisions are
 * made.
 */
public record OAuthClaims(
    String provider,
    String subject,
    String email,
    boolean emailVerified,
    String providerLogin,
    Map<String, Object> extra
) {
    /** GitHub and GitLab use id for correlation, even when Spring names the user by login. */
    static String requireUserId(Map<String, Object> attributes) {
        Object id = attributes.get("id");
        if (id instanceof Number || (id instanceof String text && !text.isBlank() && !"null".equals(text))) {
            return id.toString();
        }
        throw new OAuth2AuthenticationException(
                new OAuth2Error("missing_subject", "OAuth user info is missing a stable id", null));
    }
}
