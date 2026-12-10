package com.iflytek.skillhub.auth.connection.saml;

import com.iflytek.skillhub.auth.connection.core.ConnectionHandle;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.net.URI;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties("skillhub.auth.enterprise.saml")
public class SamlAccessProperties {
    private static final Pattern BASE_PATH = Pattern.compile("(?:/(?!\\.{1,2}(?:/|$))[A-Za-z0-9_~.-]+)*/?");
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

    public void requireApprovedEndpoint(String endpoint) {
        if (!secureUri(endpoint) || !approvedEndpoints.contains(endpoint)) {
            throw new DomainBadRequestException("error.loginConnection.saml.endpoint");
        }
    }

    private static boolean secureUri(String value) {
        if (value == null || value.length() > 2048) {
            return false;
        }
        try {
            URI uri = URI.create(value);
            return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null
                    && uri.getRawFragment() == null && uri.getPort() != 0 && uri.getPort() <= 65535;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private String base() {
        if (secureUri(publicBaseUrl)) {
            URI uri = URI.create(publicBaseUrl);
            String path = uri.getRawPath();
            if (uri.getRawQuery() == null && BASE_PATH.matcher(path).matches()) {
                return publicBaseUrl.endsWith("/") ? publicBaseUrl.substring(0, publicBaseUrl.length() - 1) : publicBaseUrl;
            }
        }
        throw new DomainBadRequestException("error.loginConnection.saml.publicBase");
    }

    public String publicBasePath() {
        return publicBaseUrl == null || publicBaseUrl.isEmpty() ? "" : URI.create(base()).getRawPath();
    }

    public String spEntityId(String handle) {
        return base() + "/saml/sp/" + new ConnectionHandle(handle).value();
    }

    public String acsUrl(String handle) {
        return base() + "/api/v1/auth/enterprise/saml/" + new ConnectionHandle(handle).value() + "/acs";
    }
}
