package com.iflytek.skillhub.auth.connection.cas;

import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_CONFIGURATION;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_SUBJECT;

import com.iflytek.skillhub.auth.connection.core.LoginConnectionRuntimeConfig;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Validated organization CAS revision, without deployment settings or credentials. */
public record CasConnectionConfiguration(
        String authority,
        String serverUrl,
        Version version,
        String subjectAttribute
) implements LoginConnectionRuntimeConfig {
    private static final Pattern AUTHORITY = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
    private static final Pattern ATTRIBUTE = Pattern.compile("[A-Za-z_][A-Za-z0-9_.:-]{0,127}");
    private static final Pattern PATH_SEGMENT = Pattern.compile("[A-Za-z0-9._~+=-]+");
    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    public enum Version {
        CAS_2_0,
        CAS_3_0
    }

    public CasConnectionConfiguration {
        authority = validateAuthority(authority);
        serverUrl = normalizeBase(serverUrl);
        if (version == null || subjectAttribute != null
                && (version != Version.CAS_3_0 || !ATTRIBUTE.matcher(subjectAttribute).matches())) {
            throw new CasProtocolException(INVALID_CONFIGURATION);
        }
    }

    /** Validates a stable identity coordinate while preserving its exact value. */
    public static String validateSubject(String subject) {
        if (subject == null || subject.isEmpty() || subject.length() > 1024
                || isInvalidSubjectBoundary(subject.codePointAt(0)) || isInvalidSubjectBoundary(subject.codePointBefore(subject.length()))
                || subject.codePoints().anyMatch(CasConnectionConfiguration::isInvalidIdentityCharacter)) {
            throw new CasProtocolException(INVALID_SUBJECT);
        }
        return subject;
    }

    static String validateAuthority(String authority) {
        if (authority == null || !AUTHORITY.matcher(authority).matches()) {
            throw new CasProtocolException(INVALID_CONFIGURATION);
        }
        return authority;
    }

    static String normalizeBase(String value) {
        if (value == null || value.length() > 512) {
            throw new CasProtocolException(INVALID_CONFIGURATION);
        }
        URI uri;
        try {
            uri = new URI(value).parseServerAuthority();
        } catch (URISyntaxException exception) {
            throw new CasProtocolException(INVALID_CONFIGURATION);
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        int port = uri.getPort();
        boolean https = "https".equalsIgnoreCase(scheme);
        if ((!https && !"http".equalsIgnoreCase(scheme)) || host == null || host.length() > 253
                || host.endsWith(".") || host.contains("%") || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || port == 0 || port > 65535
                || !uri.getRawAuthority().equals(host + (port == -1 ? "" : ":" + port))) {
            throw new CasProtocolException(INVALID_CONFIGURATION);
        }
        host = host.toLowerCase(Locale.ROOT);
        if (!https && !isLoopbackHost(host)) {
            throw new CasProtocolException(INVALID_CONFIGURATION);
        }
        String path = uri.getRawPath();
        if (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if (!path.isEmpty()) {
            for (String segment : path.substring(1).split("/", -1)) {
                if (".".equals(segment) || "..".equals(segment) || !PATH_SEGMENT.matcher(segment).matches()) {
                    throw new CasProtocolException(INVALID_CONFIGURATION);
                }
            }
        }
        return (https ? "https://" : "http://") + host
                + (port == -1 || port == (https ? 443 : 80) ? "" : ":" + port) + path;
    }

    static boolean isLoopbackHost(String host) {
        return LOOPBACK_HOSTS.contains(host);
    }

    static boolean isInvalidIdentityCharacter(int point) {
        return Character.isISOControl(point) || Character.getType(point) == Character.SURROGATE;
    }

    private static boolean isInvalidSubjectBoundary(int point) {
        return Character.isWhitespace(point) || Character.isSpaceChar(point) || Character.getType(point) == Character.FORMAT;
    }
}
