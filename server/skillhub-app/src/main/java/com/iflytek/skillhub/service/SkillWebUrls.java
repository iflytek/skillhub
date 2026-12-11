package com.iflytek.skillhub.service;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Public links use deployment configuration only, never request forwarding headers. */
@Component
public final class SkillWebUrls {
    private final String base;

    public SkillWebUrls(@Value("${skillhub.public.base-url:}") String configuredBase) {
        this.base = trustedBase(configuredBase);
    }

    String basePathOr(String fallback) {
        String path = base == null ? "" : URI.create(base).getPath();
        return path.isEmpty() ? fallback : path;
    }

    /**
     * True when the browser Origin header names this deployment's configured public
     * origin. Reverse proxies terminate TLS and forward to an internal port, so the
     * servlet request cannot be used as the comparison baseline.
     */
    public boolean matchesOrigin(String value) {
        if (base == null || value == null) return false;
        try {
            URI origin = URI.create(value.trim());
            if (origin.getRawUserInfo() != null || !"".equals(nullToEmpty(origin.getRawPath()))
                    || origin.getRawQuery() != null || origin.getRawFragment() != null
                    || origin.getHost() == null) return false;
            return sameOrigin(URI.create(base), origin);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean sameOrigin(URI configured, URI origin) {
        return configured.getScheme().equalsIgnoreCase(origin.getScheme())
                && configured.getHost().equalsIgnoreCase(origin.getHost())
                && effectivePort(configured) == effectivePort(origin);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    public String detail(String namespace, String slug) {
        if (base == null || namespace == null || slug == null) return null;
        return base + "/space/" + segment(namespace) + "/" + segment(slug);
    }

    private static String trustedBase(String value) {
        if (value == null || value.isBlank()) return null;
        String trimmed = value.trim();
        try {
            URI uri = URI.create(trimmed);
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getPort() > 65535) return null;
            return uri.toASCIIString().replaceAll("/+$", "");
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static String segment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
