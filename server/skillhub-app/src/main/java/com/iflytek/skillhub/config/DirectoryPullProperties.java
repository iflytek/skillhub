package com.iflytek.skillhub.config;

import com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol;
import com.iflytek.skillhub.domain.organization.DirectoryReconciliationRepository.Source;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Operators own credentials and approved roots. The browser can only select a profile in its organization. */
@Component
@ConfigurationProperties(prefix = "skillhub.identity.directory-pull")
public class DirectoryPullProperties {
    private boolean schedulingEnabled;
    private Map<String, Profile> profiles = Map.of();

    public record Profile(boolean enabled, String organizationId, DirectoryConnectionProtocol protocol,
                          List<String> groups, String secret, String appId, String agentId,
                          String url, String baseDn, String bindDn, long revision) {
        public Profile {
            groups = groups == null ? List.of() : groups.stream().sorted().toList();
        }

        public boolean available(String organization) {
            if (!enabled || !organization.equals(organizationId) || protocol == null || revision < 1
                    || blank(secret) || groups.isEmpty() || groups.size() > 32
                    || groups.stream().distinct().count() != groups.size() || scope().length() > 256) {
                return false;
            }
            return switch (protocol) {
                case LDAP, AD -> !blank(url) && !blank(baseDn) && !blank(bindDn) && groups.stream().allMatch(id ->
                        id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));
                case WECOM, DINGTALK -> !blank(appId) && appId.length() <= 128
                        && (protocol != DirectoryConnectionProtocol.WECOM || (!blank(agentId) && agentId.matches("[1-9][0-9]{0,17}")))
                        && groups.stream().allMatch(id -> id.matches("[1-9][0-9]{0,17}"));
                default -> false;
            };
        }

        public String scope() { return String.join(",", groups); }
        private static boolean blank(String value) { return value == null || value.isBlank(); }
        @Override public String toString() { return "Directory profile [" + protocol + "]"; }
    }

    public boolean isSchedulingEnabled() { return schedulingEnabled; }
    public void setSchedulingEnabled(boolean enabled) { schedulingEnabled = enabled; }
    public Map<String, Profile> getProfiles() { return profiles; }
    public void setProfiles(Map<String, Profile> profiles) {
        if (profiles.keySet().stream().anyMatch(key -> key.equals("feishu") || !key.matches("[a-z0-9-]{1,64}"))) {
            throw new IllegalArgumentException("Invalid directory profile key");
        }
        this.profiles = Map.copyOf(profiles);
    }

    public boolean allows(String organization, DirectoryConnectionProtocol protocol, Source source) {
        var profile = profiles.get(source.profile());
        return profile != null && profile.protocol() == protocol && profile.available(organization)
                && profile.scope().equals(source.groupId()) && source.appId().equals(identity(profile));
    }

    public String identity(Profile profile) {
        return switch (profile.protocol()) {
            case LDAP, AD -> profile.protocol().name();
            default -> profile.appId();
        };
    }
}
