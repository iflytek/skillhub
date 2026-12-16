package com.iflytek.skillhub.auth.connection.dingtalk;

import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.net.URI;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Non-secret configuration for one organization DingTalk login connection. The app secret lives
 * in the connection secret envelope; this record is stored verbatim on the immutable revision.
 *
 * <p>Endpoints default to the DingTalk cloud service. Overrides exist for private gateways and
 * local reference services; they must use HTTPS unless the host is a loopback address, so a test
 * fixture cannot turn production into a plaintext credential sink.
 */
public record DingTalkConnectionConfiguration(
        String appKey,
        String authorizeUri,
        String tokenUri,
        String userInfoUri,
        String corpTokenUri,
        String corpMemberUri
) {
    public static final String DEFAULT_AUTHORIZE_URI = "https://login.dingtalk.com/oauth2/auth";
    public static final String DEFAULT_TOKEN_URI = "https://api.dingtalk.com/v1.0/oauth2/userAccessToken";
    public static final String DEFAULT_USER_INFO_URI = "https://api.dingtalk.com/v1.0/contact/users/me";
    public static final String DEFAULT_CORP_TOKEN_URI = "https://api.dingtalk.com/v1.0/oauth2/accessToken";
    public static final String DEFAULT_CORP_MEMBER_URI = "https://oapi.dingtalk.com/topapi/user/getbyunionid";

    private static final Pattern APP_KEY = Pattern.compile("[A-Za-z0-9_-]{4,64}");
    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "localhost", "::1", "[::1]");

    public DingTalkConnectionConfiguration {
        appKey = appKey == null ? "" : appKey.strip();
        if (!APP_KEY.matcher(appKey).matches()) {
            throw invalid();
        }
        authorizeUri = normalizeEndpoint(authorizeUri, DEFAULT_AUTHORIZE_URI);
        tokenUri = normalizeEndpoint(tokenUri, DEFAULT_TOKEN_URI);
        userInfoUri = normalizeEndpoint(userInfoUri, DEFAULT_USER_INFO_URI);
        corpTokenUri = normalizeEndpoint(corpTokenUri, DEFAULT_CORP_TOKEN_URI);
        corpMemberUri = normalizeEndpoint(corpMemberUri, DEFAULT_CORP_MEMBER_URI);
    }

    public String resolvedAuthorizeUri() {
        return authorizeUri;
    }

    public String resolvedTokenUri() {
        return tokenUri;
    }

    public String resolvedUserInfoUri() {
        return userInfoUri;
    }

    public String resolvedCorpTokenUri() {
        return corpTokenUri;
    }

    public String resolvedCorpMemberUri() {
        return corpMemberUri;
    }

    private static String normalizeEndpoint(String value, String fallback) {
        String candidate = value == null || value.isBlank() ? fallback : value.strip();
        try {
            URI uri = URI.create(candidate);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost();
            boolean loopback = host != null && LOOPBACK_HOSTS.contains(host);
            if (host == null || host.isBlank() || host.length() > 253
                    || !(("https".equals(scheme)) || (loopback && "http".equals(scheme)))
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null || uri.getRawQuery() != null
                    || uri.getPort() < -1 || uri.getPort() == 0 || uri.getPort() > 65535
                    || !uri.normalize().equals(uri)) {
                throw invalid();
            }
            return candidate;
        } catch (IllegalArgumentException badConfiguration) {
            throw invalid();
        }
    }

    private static DomainBadRequestException invalid() {
        return new DomainBadRequestException("error.loginConnection.config.invalid");
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof DingTalkConnectionConfiguration that)) {
            return false;
        }
        return appKey.equals(that.appKey)
                && authorizeUri.equals(that.authorizeUri)
                && tokenUri.equals(that.tokenUri)
                && userInfoUri.equals(that.userInfoUri)
                && corpTokenUri.equals(that.corpTokenUri)
                && corpMemberUri.equals(that.corpMemberUri);
    }

    @Override
    public int hashCode() {
        return Objects.hash(appKey, authorizeUri, tokenUri, userInfoUri, corpTokenUri, corpMemberUri);
    }
}
