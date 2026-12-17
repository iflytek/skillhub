package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.oauth.OAuthLoginRedirectSupport;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** Validates employee destinations before carrying them through an enterprise login. */
final class EnterpriseLoginReturnTarget {
    private static final Pattern DOT_SEGMENT = Pattern.compile("(?:^|/)\\.{1,2}(?:/|$)");
    private static final Pattern AUTH_PATH = Pattern.compile("^/(?:api|oauth2|login|register|reset-password)(?:[;/]|$)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PROOF_PARAMETER = Pattern.compile("attempt|ticket|state|code|assertion|nonce|access_token|id_token|refresh_token",
            Pattern.CASE_INSENSITIVE);

    private EnterpriseLoginReturnTarget() {
    }

    static String resolve(String candidate, String webBasePath) {
        String target = sanitize(candidate, webBasePath);
        return target == null ? OAuthLoginRedirectSupport.DEFAULT_TARGET_URL : target;
    }

    static String sanitize(String candidate, String webBasePath) {
        if (candidate == null || candidate.length() > 2048
                || !candidate.equals(OAuthLoginRedirectSupport.sanitizeReturnTo(candidate))) {
            return null;
        }
        try {
            URI uri = URI.create(candidate);
            String path = uri.getPath();
            if (path == null || !path.equals(OAuthLoginRedirectSupport.sanitizeReturnTo(path))
                    || DOT_SEGMENT.matcher(path).find() || AUTH_PATH.matcher(path).find()
                    || (!webBasePath.isEmpty() && path.startsWith(webBasePath + "/")
                            && AUTH_PATH.matcher(path.substring(webBasePath.length())).find())
                    || containsProof(uri.getRawQuery()) || containsProof(uri.getRawFragment())) {
                return null;
            }
            return candidate;
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static boolean containsProof(String parameters) {
        if (parameters == null) {
            return false;
        }
        for (String parameter : parameters.split("&")) {
            int separator = parameter.indexOf('=');
            String key = separator < 0 ? parameter : parameter.substring(0, separator);
            if (PROOF_PARAMETER.matcher(URLDecoder.decode(key, StandardCharsets.UTF_8)).matches()) {
                return true;
            }
        }
        return false;
    }
}
