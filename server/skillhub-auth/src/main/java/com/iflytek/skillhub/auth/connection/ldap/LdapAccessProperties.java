package com.iflytek.skillhub.auth.connection.ldap;

import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Reason.INVALID_CONFIGURATION;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Deployment-controlled organization and directory endpoint approvals. */
@Component
@ConfigurationProperties("skillhub.auth.enterprise.ldap")
public class LdapAccessProperties {
    private boolean enabled;
    private boolean selfLinkEnabled;
    private Set<String> allowedOrganizations = Set.of();
    private Map<String, Set<String>> approvedEndpoints = Map.of();
    private Map<String, List<String>> approvedAuthentikEndpoints = Map.of();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isSelfLinkEnabled() {
        return selfLinkEnabled;
    }

    public void setSelfLinkEnabled(boolean selfLinkEnabled) {
        this.selfLinkEnabled = selfLinkEnabled;
    }

    public Set<String> getAllowedOrganizations() {
        return allowedOrganizations;
    }

    public void setAllowedOrganizations(Set<String> allowedOrganizations) {
        this.allowedOrganizations = Set.copyOf(allowedOrganizations);
    }

    public Map<String, Set<String>> getApprovedEndpoints() {
        return approvedEndpoints;
    }

    public void setApprovedEndpoints(Map<String, Set<String>> approvedEndpoints) {
        Map<String, Set<String>> normalized = new HashMap<>();
        approvedEndpoints.forEach((authority, endpoints) -> normalized.put(
                LdapConnectionConfiguration.validateAuthority(authority),
                endpoints.stream()
                        .map(LdapConnectionConfiguration::normalizeEndpoint)
                        .collect(Collectors.toUnmodifiableSet())));
        this.approvedEndpoints = Map.copyOf(normalized);
    }

    public Map<String, List<String>> getApprovedAuthentikEndpoints() {
        return approvedAuthentikEndpoints;
    }

    public void setApprovedAuthentikEndpoints(Map<String, List<String>> approvedAuthentikEndpoints) {
        Map<String, List<String>> normalized = new HashMap<>();
        approvedAuthentikEndpoints.forEach((authority, endpoints) -> normalized.put(
                LdapConnectionConfiguration.validateAuthority(authority),
                endpoints.stream().map(LdapConnectionConfiguration::normalizeEndpoint).toList()));
        this.approvedAuthentikEndpoints = Map.copyOf(normalized);
    }

    public boolean allowsOrganization(String slug) {
        return enabled && slug != null && allowedOrganizations.contains(slug);
    }

    public void validateApproval(LdapConnectionConfiguration configuration) {
        String authority = configuration.authority();
        String endpoint = configuration.url();
        if (!enabled || !approvedEndpoints.getOrDefault(authority, Set.of()).contains(endpoint)
                || (configuration.directoryType() == LdapDirectoryType.AUTHENTIK
                && !approvedAuthentikEndpoints.getOrDefault(authority, List.of()).contains(endpoint))) {
            throw new LdapDirectoryException(INVALID_CONFIGURATION);
        }
    }
}
