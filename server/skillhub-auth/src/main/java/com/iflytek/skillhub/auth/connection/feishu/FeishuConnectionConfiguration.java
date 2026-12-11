package com.iflytek.skillhub.auth.connection.feishu;

import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Non-secret configuration for one organization Feishu login connection. The app secret lives in
 * the connection secret envelope; this record is stored verbatim on the immutable revision.
 *
 * <p>Endpoints default to the Feishu cloud service. Overrides exist for Lark international,
 * private gateways and the local reference service; they must use HTTPS unless the host is a
 * loopback address, so a test fixture cannot turn production into a plaintext credential sink.
 */
public record FeishuConnectionConfiguration(
        String appId,
        List<String> tenantKeys,
        String authorizeUri,
        String tokenUri,
        String userInfoUri
) {

    public static final String DEFAULT_AUTHORIZE_URI = "https://accounts.feishu.cn/open-apis/authen/v1/authorize";
    public static final String DEFAULT_TOKEN_URI = "https://accounts.feishu.cn/oauth/v3/token";
    public static final String DEFAULT_USER_INFO_URI = "https://open.feishu.cn/open-apis/authen/v1/user_info";

    private static final Pattern APP_ID = Pattern.compile("cli_[A-Za-z0-9]{4,60}");
    private static final Pattern TENANT_KEY = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "localhost", "::1");

    public FeishuConnectionConfiguration {
        appId = appId == null ? "" : appId.strip();
        if (!APP_ID.matcher(appId).matches()) {
            throw invalid();
        }
        tenantKeys = tenantKeys == null ? List.of() : List.copyOf(tenantKeys);
        for (String tenantKey : tenantKeys) {
            String normalized = tenantKey == null ? "" : tenantKey.strip();
            if (!TENANT_KEY.matcher(normalized).matches()) {
                throw invalid();
            }
        }
        authorizeUri = normalizeEndpoint(authorizeUri, DEFAULT_AUTHORIZE_URI);
        tokenUri = normalizeEndpoint(tokenUri, DEFAULT_TOKEN_URI);
        userInfoUri = normalizeEndpoint(userInfoUri, DEFAULT_USER_INFO_URI);
    }

    public List<String> tenantKeys() {
        return List.copyOf(tenantKeys);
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

    public boolean allowsTenant(String tenantKey) {
        return tenantKeys.isEmpty()
                || (tenantKey != null && tenantKeys.stream().anyMatch(key -> key.equalsIgnoreCase(tenantKey)));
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
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null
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
        if (!(other instanceof FeishuConnectionConfiguration that)) {
            return false;
        }
        return appId.equals(that.appId)
                && tenantKeys.equals(that.tenantKeys)
                && authorizeUri.equals(that.authorizeUri)
                && tokenUri.equals(that.tokenUri)
                && userInfoUri.equals(that.userInfoUri);
    }

    @Override
    public int hashCode() {
        return Objects.hash(appId, tenantKeys, authorizeUri, tokenUri, userInfoUri);
    }
}
