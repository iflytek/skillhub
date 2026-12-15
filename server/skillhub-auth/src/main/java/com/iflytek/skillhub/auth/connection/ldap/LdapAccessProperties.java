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
    private Map<String, CustomProfile> approvedCustomProfiles = Map.of();

    public record CustomProfile(String organization, String url, String baseDn, List<String> loginAttributes,
                                String userClass, String stableAttribute) {
        public CustomProfile {
            if (organization == null || organization.isBlank() || loginAttributes == null || loginAttributes.isEmpty()) {
                throw new LdapDirectoryException(INVALID_CONFIGURATION);
            }
            url = LdapConnectionConfiguration.normalizeEndpoint(url);
            baseDn = LdapConnectionConfiguration.validateDn(baseDn).toNormalizedString();
            loginAttributes = List.copyOf(loginAttributes);
            for (String login : loginAttributes) {
                LdapConnectionConfiguration.validateAttribute(login);
                LdapSyncProfile.validateCustomRule(stableAttribute, userClass, login);
            }
        }

        private boolean matches(LdapConnectionConfiguration configuration) {
            return url.equals(configuration.url())
                    && configuration.stableAttribute() != null && stableAttribute.equalsIgnoreCase(configuration.stableAttribute())
                    && userClass.equalsIgnoreCase(configuration.userClass())
                    && loginAttributes.stream().anyMatch(configuration.loginAttribute()::equalsIgnoreCase)
                    && LdapConnectionConfiguration.validateDn(configuration.baseDn())
                    .isDescendantOf(LdapConnectionConfiguration.validateDn(baseDn), true);
        }
    }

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

    public Map<String, CustomProfile> getApprovedCustomProfiles() {
        return approvedCustomProfiles;
    }

    public void setApprovedCustomProfiles(Map<String, CustomProfile> profiles) {
        profiles.keySet().forEach(LdapConnectionConfiguration::validateAuthority);
        this.approvedCustomProfiles = Map.copyOf(profiles);
    }

    public LdapConnectionConfiguration loginConfiguration(String authority, String url, LdapDirectoryType directoryType,
                                                          String baseDn, String loginAttribute, String bindDn) {
        if (directoryType != LdapDirectoryType.CUSTOM) {
            return new LdapConnectionConfiguration(authority, url, directoryType, baseDn, loginAttribute, bindDn);
        }
        var profile = approvedCustomProfiles.get(LdapConnectionConfiguration.validateAuthority(authority));
        if (profile == null) {
            throw new LdapDirectoryException(INVALID_CONFIGURATION);
        }
        return new LdapConnectionConfiguration(authority, url, directoryType, baseDn, loginAttribute, bindDn,
                profile.stableAttribute(), profile.userClass());
    }

    public void validateApproval(LdapConnectionConfiguration configuration, String organization) {
        validateApproval(configuration);
        if (!allowsOrganization(organization) || (configuration.directoryType() == LdapDirectoryType.CUSTOM
                && !approvedCustomProfiles.get(configuration.authority()).organization().equals(organization))) {
            throw new LdapDirectoryException(INVALID_CONFIGURATION);
        }
    }

    public boolean allowsOrganization(String slug) {
        return enabled && slug != null && allowedOrganizations.contains(slug);
    }

    public void validateApproval(LdapConnectionConfiguration configuration) {
        String authority = configuration.authority();
        String endpoint = configuration.url();
        var custom = approvedCustomProfiles.get(authority);
        if (!enabled || !approvedEndpoints.getOrDefault(authority, Set.of()).contains(endpoint)
                || (configuration.directoryType() == LdapDirectoryType.CUSTOM
                    && (custom == null || !custom.matches(configuration) || !allowsOrganization(custom.organization())
                        || approvedAuthentikEndpoints.values().stream().anyMatch(urls -> urls.contains(endpoint))))
                || (configuration.directoryType() != LdapDirectoryType.CUSTOM && custom != null && custom.url().equals(endpoint))
                || (configuration.directoryType() == LdapDirectoryType.AUTHENTIK
                && !approvedAuthentikEndpoints.getOrDefault(authority, List.of()).contains(endpoint))) {
            throw new LdapDirectoryException(INVALID_CONFIGURATION);
        }
    }
}
