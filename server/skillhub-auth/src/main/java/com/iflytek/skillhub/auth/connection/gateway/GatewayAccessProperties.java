package com.iflytek.skillhub.auth.connection.gateway;

import com.iflytek.skillhub.auth.connection.core.ConnectionHandle;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties("skillhub.auth.enterprise.gateway")
public class GatewayAccessProperties {
    private boolean enabled;
    private Set<String> allowedOrganizations = Set.of();
    private Set<String> approvedEndpoints = Set.of();
    private String publicBaseUrl;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Set<String> getAllowedOrganizations() { return allowedOrganizations; }
    public void setAllowedOrganizations(Set<String> value) { allowedOrganizations = Set.copyOf(value); }
    public Set<String> getApprovedEndpoints() { return approvedEndpoints; }
    public void setApprovedEndpoints(Set<String> value) { approvedEndpoints = Set.copyOf(value); }
    public String getPublicBaseUrl() { return publicBaseUrl; }
    public void setPublicBaseUrl(String value) { publicBaseUrl = value; }

    public boolean allowsOrganization(String slug) {
        return enabled && slug != null && allowedOrganizations.contains(slug);
    }

    public void requireApproved(String loginUrl) {
        if (!approvedEndpoints.contains(loginUrl)) {
            throw GatewayConnectionConfiguration.invalid();
        }
    }

    private String base() {
        GatewayConnectionConfiguration.https(publicBaseUrl);
        return publicBaseUrl.endsWith("/") ? publicBaseUrl.substring(0, publicBaseUrl.length() - 1) : publicBaseUrl;
    }

    public String publicBasePath() {
        return java.net.URI.create(base()).getRawPath();
    }

    public String callbackUrl(String handle) {
        return base() + "/api/v1/auth/enterprise/gateway/" + new ConnectionHandle(handle).value() + "/callback";
    }
}
