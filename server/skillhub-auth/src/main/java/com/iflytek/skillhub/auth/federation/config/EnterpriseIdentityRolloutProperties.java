package com.iflytek.skillhub.auth.federation.config;

import com.iflytek.skillhub.auth.connection.workplace.Workplace;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Organization-scoped rollout controls shared by enterprise identity capabilities. */
@ConfigurationProperties(prefix = "skillhub.enterprise")
public class EnterpriseIdentityRolloutProperties {

    private Set<String> organizationAllowlist = Set.of();
    private boolean oidcLoginEnabled;
    private boolean oidcSelfLinkEnabled;
    private String oidcCallbackBaseUri = "";
    private boolean dingtalkLoginEnabled;
    private boolean wecomLoginEnabled;

    public boolean isDingtalkLoginEnabled() { return dingtalkLoginEnabled; }
    public void setDingtalkLoginEnabled(boolean enabled) { dingtalkLoginEnabled = enabled; }
    public boolean isWecomLoginEnabled() { return wecomLoginEnabled; }
    public void setWecomLoginEnabled(boolean enabled) { wecomLoginEnabled = enabled; }

    public boolean allowsWorkplace(Workplace provider, String organizationId) {
        return switch (provider) {
            case DINGTALK -> allowsOidcLogin(organizationId);
            case WECOM -> organizationAllowlist.contains(organizationId) && wecomLoginEnabled;
        };
    }

    public Set<String> getOrganizationAllowlist() {
        return organizationAllowlist;
    }

    public boolean isOidcLoginEnabled() {
        return oidcLoginEnabled;
    }

    public boolean allowsOidcLogin(String organizationId) {
        return isOidcLoginEnabled() && getOrganizationAllowlist().contains(organizationId);
    }

    public void setOidcLoginEnabled(boolean oidcLoginEnabled) {
        this.oidcLoginEnabled = oidcLoginEnabled;
    }

    public boolean isOidcSelfLinkEnabled() {
        return oidcSelfLinkEnabled;
    }

    public void setOidcSelfLinkEnabled(boolean oidcSelfLinkEnabled) {
        this.oidcSelfLinkEnabled = oidcSelfLinkEnabled;
    }

    public String getOidcCallbackBaseUri() {
        return oidcCallbackBaseUri;
    }

    public void setOidcCallbackBaseUri(String oidcCallbackBaseUri) {
        this.oidcCallbackBaseUri = oidcCallbackBaseUri == null ? "" : oidcCallbackBaseUri.strip();
    }

    public URI callbackUri(String publicHandle) {
        URI base = callbackBaseUri();
        return URI.create(base.getScheme() + "://" + base.getRawAuthority() + callbackBasePath(base)
                + "/api/v1/auth/enterprise/" + publicHandle + "/callback");
    }

    public String callbackBasePath() {
        return callbackBasePath(callbackBaseUri());
    }

    private URI callbackBaseUri() {
        if (oidcCallbackBaseUri.isBlank()) {
            throw new IllegalStateException("enterprise OIDC callback origin is unavailable");
        }
        URI base = URI.create(oidcCallbackBaseUri);
        if (!"https".equalsIgnoreCase(base.getScheme()) || base.getRawQuery() != null
                || base.getRawFragment() != null || base.getRawUserInfo() != null) {
            throw new IllegalStateException("enterprise OIDC callback origin is invalid");
        }
        return base;
    }

    private static String callbackBasePath(URI base) {
        String path = base.getRawPath().replaceFirst("/$", "");
        if (!path.matches("(/[A-Za-z0-9._~-]+)*") || !base.normalize().getRawPath().equals(base.getRawPath())
                || path.endsWith("/.") || path.endsWith("/..")) {
            throw new IllegalStateException("enterprise OIDC callback path is invalid");
        }
        return path;
    }

    public void setOrganizationAllowlist(Set<String> organizationAllowlist) {
        Objects.requireNonNull(organizationAllowlist, "organization allowlist must not be null");
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String organizationId : organizationAllowlist) {
            Objects.requireNonNull(organizationId, "organization allowlist must not contain null values");
            String value = organizationId.trim();
            if (value.isEmpty()) {
                throw new IllegalArgumentException("organization allowlist must not contain blank values");
            }
            normalized.add(value);
        }
        this.organizationAllowlist = Set.copyOf(normalized);
    }
}
