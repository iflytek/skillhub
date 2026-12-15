package com.iflytek.skillhub.config;

import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryType;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Only deployment configuration may specify an endpoint, identity rule or directory object class. */
@ConfigurationProperties("skillhub.identity.ldap-sync")
public record LdapSyncProperties(boolean enabled, Map<String, Approval> profiles,
        @DefaultValue("15") int minIntervalMinutes, @DefaultValue("300") int leaseSeconds,
        @DefaultValue("200") int pageSize, @DefaultValue("100") int maxPages,
        @DefaultValue("10000") int maxUsers, @DefaultValue("2000") int maxGroups,
        @DefaultValue("50000") int maxEdges) {
    public LdapSyncProperties {
        profiles = profiles == null ? Map.of() : Map.copyOf(profiles);
        if (minIntervalMinutes < 1 || leaseSeconds < 1 || pageSize < 1 || maxPages < 1
                || maxUsers < 1 || maxGroups < 1 || maxEdges < 1) {
            throw new IllegalArgumentException("LDAP directory limits must be positive");
        }
    }

    public record Approval(String organizationId, String authority, String url, LdapDirectoryType type,
            String baseDn, String groupBaseDn, List<String> loginAttributes, List<String> profileAttributes,
            List<String> memberAttributes, String stableAttribute, String userClass, String groupIdAttribute,
            String groupClass, String disableAttribute, String disableValue, String loginConnectionId,
            @DefaultValue("1") String revision) {
        public Approval {
            if (type == null || organizationId == null || authority == null || baseDn == null || url == null) {
                throw new IllegalArgumentException("Incomplete directory approval");
            }
            switch (type) {
                case OPENLDAP -> {
                    stableAttribute = groupIdAttribute = "entryUUID";
                    if (userClass == null) userClass = "inetOrgPerson";
                    if (groupClass == null) groupClass = "groupOfNames";
                }
                case ACTIVE_DIRECTORY -> {
                    stableAttribute = groupIdAttribute = "objectGUID";
                    userClass = "user";
                    groupClass = "group";
                    if (disableAttribute != null) {
                        if (!"userAccountControl".equals(disableAttribute)) throw new IllegalArgumentException("AD status");
                        disableValue = "ACCOUNTDISABLE";
                    }
                }
                case AUTHENTIK -> {
                    stableAttribute = "uid";
                    userClass = "goauthentik.io/ldap/user";
                    groupClass = "goauthentik.io/ldap/group";
                    loginAttributes = List.of("cn");
                }
                case CUSTOM -> {
                    if (stableAttribute == null || userClass == null) throw new IllegalArgumentException("Custom ID");
                }
            }
            if (loginAttributes == null) loginAttributes = List.of(type == LdapDirectoryType.ACTIVE_DIRECTORY
                    ? "sAMAccountName" : "uid");
            if (profileAttributes == null) profileAttributes = List.of("displayName", "cn", "mail");
            if (memberAttributes == null) memberAttributes = List.of("member");
            if (groupBaseDn != null && (groupIdAttribute == null || groupClass == null)) {
                throw new IllegalArgumentException("A group scope needs a stable group identifier and object class");
            }
        }
    }
}
