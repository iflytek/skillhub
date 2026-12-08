package com.iflytek.skillhub.auth.connection.cas;

import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_CONFIGURATION;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_SERVICE;

import com.iflytek.skillhub.auth.connection.core.ConnectionHandle;
import java.net.URI;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Deployment-controlled organization, CAS server and public callback boundaries. */
@Component
@ConfigurationProperties("skillhub.auth.enterprise.cas")
public class CasAccessProperties {
    private static final String CALLBACK_PREFIX = "/api/v1/auth/enterprise/cas/";
    private static final String CALLBACK_SUFFIX = "/callback";
    private static final Pattern STATE = Pattern.compile("state=[A-Za-z0-9_-]{1,128}");

    private boolean enabled;
    private boolean selfLinkEnabled;
    private boolean allowInsecureLoopback;
    private String publicBaseUrl;
    private Set<String> allowedOrganizations = Set.of();
    private Map<String, Set<String>> approvedEndpoints = Map.of();
    private Map<String, Set<String>> entryApprovals = Map.of();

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

    public boolean isAllowInsecureLoopback() {
        return allowInsecureLoopback;
    }

    public void setAllowInsecureLoopback(boolean allowInsecureLoopback) {
        this.allowInsecureLoopback = allowInsecureLoopback;
    }

    public String getPublicBaseUrl() {
        return publicBaseUrl;
    }

    public void setPublicBaseUrl(String publicBaseUrl) {
        this.publicBaseUrl = publicBaseUrl;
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
                CasConnectionConfiguration.validateAuthority(authority),
                endpoints.stream().map(CasConnectionConfiguration::normalizeBase).collect(Collectors.toUnmodifiableSet())));
        this.approvedEndpoints = Map.copyOf(normalized);
    }

    public Set<String> getApprovedEndpointEntries() {
        return entryApprovals.entrySet().stream()
                .flatMap(entry -> entry.getValue().stream().map(url -> entry.getKey() + "=" + url))
                .collect(Collectors.toUnmodifiableSet());
    }

    public void setApprovedEndpointEntries(Set<String> entries) {
        Map<String, Set<String>> normalized = new HashMap<>();
        for (String entry : entries) {
            int separator = entry.indexOf('=');
            if (separator <= 0) {
                throw new CasProtocolException(INVALID_CONFIGURATION);
            }
            String authority = CasConnectionConfiguration.validateAuthority(entry.substring(0, separator));
            String endpoint = CasConnectionConfiguration.normalizeBase(entry.substring(separator + 1));
            normalized.computeIfAbsent(authority, key -> new HashSet<>()).add(endpoint);
        }
        normalized.replaceAll((authority, endpoints) -> Set.copyOf(endpoints));
        entryApprovals = Map.copyOf(normalized);
    }

    public boolean allowsOrganization(String slug) {
        return enabled && slug != null && allowedOrganizations.contains(slug);
    }

    public void validateApproval(CasConnectionConfiguration configuration) {
        String authority = configuration.authority();
        String endpoint = configuration.serverUrl();
        if (!enabled || (!approvedEndpoints.getOrDefault(authority, Set.of()).contains(endpoint)
                && !entryApprovals.getOrDefault(authority, Set.of()).contains(endpoint))) {
            throw new CasProtocolException(INVALID_CONFIGURATION);
        }
        requireSecureBase(configuration.serverUrl());
        callbackBase();
    }

    public URI callbackUri(String publicHandle) {
        if (!isConnectionHandle(publicHandle)) {
            throw new CasProtocolException(INVALID_CONFIGURATION);
        }
        return URI.create(callbackBase() + CALLBACK_PREFIX + publicHandle + CALLBACK_SUFFIX);
    }

    public String callbackBasePath() {
        if (publicBaseUrl == null || publicBaseUrl.isEmpty()) {
            return "";
        }
        return URI.create(callbackBase()).getRawPath();
    }

    void validateService(String service, boolean requireState) {
        String prefix = callbackBase() + CALLBACK_PREFIX;
        if (service == null || service.length() > 4096 || !service.startsWith(prefix)) {
            throw new CasProtocolException(INVALID_SERVICE);
        }
        int queryStart = service.indexOf('?');
        String callback = queryStart == -1 ? service : service.substring(0, queryStart);
        if (!callback.endsWith(CALLBACK_SUFFIX)
                || callback.length() <= prefix.length() + CALLBACK_SUFFIX.length()
                || !isConnectionHandle(callback.substring(prefix.length(), callback.length() - CALLBACK_SUFFIX.length()))
                || (queryStart == -1 ? requireState : !STATE.matcher(service.substring(queryStart + 1)).matches())) {
            throw new CasProtocolException(INVALID_SERVICE);
        }
    }

    private String callbackBase() {
        String base = CasConnectionConfiguration.normalizeBase(publicBaseUrl);
        requireSecureBase(base);
        return base;
    }

    private void requireSecureBase(String base) {
        // normalizeBase already restricts cleartext URLs to canonical loopback hosts.
        if (!allowInsecureLoopback && base.startsWith("http://")) {
            throw new CasProtocolException(INVALID_CONFIGURATION);
        }
    }

    private static boolean isConnectionHandle(String handle) {
        try {
            return handle != null && new ConnectionHandle(handle).value().equals(handle);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }
}
