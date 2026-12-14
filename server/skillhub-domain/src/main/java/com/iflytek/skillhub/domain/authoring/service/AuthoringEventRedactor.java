package com.iflytek.skillhub.domain.authoring.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Redacts credentials and bounds payload size before authoring validation events, run
 * summaries, and finding messages are persisted or streamed over SSE.
 *
 * <p>Applied at the domain persistence boundary ({@link ValidationRunService}) so every
 * reader — REST history, SSE live stream, and Last-Event-ID replay — observes the same
 * sanitized view.
 */
public final class AuthoringEventRedactor {

    public static final String REDACTED = "[REDACTED]";
    public static final int MAX_STRING_LENGTH = 16_384;
    public static final int MAX_DEPTH = 16;
    public static final int MAX_COLLECTION_ELEMENTS = 500;
    private static final String TRUNCATED_SUFFIX = "... [truncated]";

    private static final Set<String> SAFE_TOKEN_METRIC_KEYS = Set.of(
            "tokencount", "maxtokens", "prompttokens", "completiontokens",
            "totaltokens", "inputtokens", "outputtokens", "cachedtokens", "tokentype");

    private static final Set<String> SENSITIVE_KEY_SEGMENTS = Set.of(
            "authorization", "proxyauthorization", "apikey", "accesstoken",
            "refreshtoken", "idtoken", "bearertoken", "authtoken", "sessiontoken",
            "clientsecret", "secretkey", "privatekey", "password", "passwd",
            "cookie", "setcookie", "credential", "credentials", "xapikey",
            "xauthtoken", "secret", "token");

    private static final Pattern PEM_PRIVATE_KEY = Pattern.compile(
            "-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----");
    private static final Pattern BEARER_OR_BASIC = Pattern.compile(
            "(?i)\\b((?:Bearer|Basic)\\s+)[A-Za-z0-9._~+/=-]{8,}");
    private static final Pattern URL_CREDENTIALS = Pattern.compile(
            "(\\bhttps?://)([^/\\s:@]{1,128}:[^/\\s@]{1,128})@");
    private static final Pattern KNOWN_API_KEYS = Pattern.compile(
            "\\b(?:"
                    + "sk-(?:proj-|ant-|live-|test-)?[A-Za-z0-9_-]{16,}"
                    + "|(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{20,}"
                    + "|github_pat_[A-Za-z0-9_]{20,}"
                    + "|glpat-[A-Za-z0-9_-]{16,}"
                    + "|AKIA[0-9A-Z]{16}"
                    + "|xox[baprs]-[A-Za-z0-9-]{10,}"
                    + ")\\b");
    private static final Pattern KV_SECRET_ASSIGNMENT = Pattern.compile(
            "(?i)(\\b[A-Z0-9_.-]*(?:API_?KEY|SECRET|PASSWORD|PASSWD|ACCESS_?TOKEN|AUTH_?TOKEN|REFRESH_?TOKEN|PRIVATE_?KEY)\\b\\s*[:=]\\s*[\"']?)([^\\s\"',;}\\]]{4,})([\"']?)");

    private AuthoringEventRedactor() {
    }

    /** Returns a sanitized deep copy of a JSON-compatible event/summary payload map. */
    public static Map<String, Object> sanitizePayload(Map<String, Object> payload) {
        if (payload == null) {
            return null;
        }
        return sanitizeMap(payload, 0);
    }

    /** Scrubs inline credentials and bounds string length. */
    public static String sanitizeText(String text) {
        if (text == null) {
            return null;
        }
        String scrubbed = scrubInlineSecrets(text);
        if (scrubbed.length() <= MAX_STRING_LENGTH) {
            return scrubbed;
        }
        return scrubbed.substring(0, MAX_STRING_LENGTH) + TRUNCATED_SUFFIX;
    }

    private static Map<String, Object> sanitizeMap(Map<?, ?> input, int depth) {
        Map<String, Object> result = new LinkedHashMap<>();
        int count = 0;
        for (Map.Entry<?, ?> entry : input.entrySet()) {
            if (count >= MAX_COLLECTION_ELEMENTS) {
                result.put("_truncated", true);
                break;
            }
            String key = entry.getKey() == null ? "null" : String.valueOf(entry.getKey());
            Object value = entry.getValue();
            if (isSensitiveKey(key)) {
                result.put(key, value == null ? null : REDACTED);
            } else {
                result.put(key, sanitizeValue(value, depth + 1));
            }
            count++;
        }
        return result;
    }

    private static Object sanitizeValue(Object value, int depth) {
        if (value == null) {
            return null;
        }
        if (value instanceof String str) {
            return sanitizeText(str);
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value;
        }
        if (depth >= MAX_DEPTH) {
            return TRUNCATED_SUFFIX;
        }
        if (value instanceof Map<?, ?> map) {
            return sanitizeMap(map, depth);
        }
        if (value instanceof Collection<?> collection) {
            List<Object> sanitized = new ArrayList<>(Math.min(collection.size(), MAX_COLLECTION_ELEMENTS));
            int count = 0;
            for (Object item : collection) {
                if (count >= MAX_COLLECTION_ELEMENTS) {
                    sanitized.add(TRUNCATED_SUFFIX);
                    break;
                }
                sanitized.add(sanitizeValue(item, depth + 1));
                count++;
            }
            return sanitized;
        }
        if (value.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(value);
            List<Object> sanitized = new ArrayList<>(Math.min(length, MAX_COLLECTION_ELEMENTS));
            for (int i = 0; i < length; i++) {
                if (i >= MAX_COLLECTION_ELEMENTS) {
                    sanitized.add(TRUNCATED_SUFFIX);
                    break;
                }
                sanitized.add(sanitizeValue(java.lang.reflect.Array.get(value, i), depth + 1));
            }
            return sanitized;
        }
        return sanitizeText(String.valueOf(value));
    }

    static boolean isSensitiveKey(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String normalized = key.toLowerCase(Locale.ROOT).replaceAll("[_\\-\\s.]", "");
        if (SAFE_TOKEN_METRIC_KEYS.contains(normalized)) {
            return false;
        }
        for (String segment : SENSITIVE_KEY_SEGMENTS) {
            if (normalized.equals(segment) || normalized.endsWith(segment)) {
                return true;
            }
        }
        return false;
    }

    private static String scrubInlineSecrets(String input) {
        String out = PEM_PRIVATE_KEY.matcher(input).replaceAll(REDACTED);
        out = BEARER_OR_BASIC.matcher(out).replaceAll("$1" + REDACTED);
        out = URL_CREDENTIALS.matcher(out).replaceAll("$1" + REDACTED + "@");
        out = KNOWN_API_KEYS.matcher(out).replaceAll(REDACTED);
        out = KV_SECRET_ASSIGNMENT.matcher(out).replaceAll("$1" + REDACTED + "$3");
        return out;
    }
}
