package com.iflytek.skillhub.service.directory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.ldap.LdapConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryType;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncProfile;
import com.iflytek.skillhub.config.LdapSyncProperties;
import com.iflytek.skillhub.config.LdapSyncProperties.Approval;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.LdapSyncDtos.Config;
import com.iflytek.skillhub.dto.LdapSyncDtos.Template;
import com.iflytek.skillhub.service.EnterpriseLdapConnectionService;
import com.unboundid.ldap.sdk.DN;
import com.unboundid.ldap.sdk.LDAPException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
class LdapSyncProfiles {
    private final LdapSyncProperties settings;
    private final EnterpriseLdapConnectionService login;
    private final ObjectMapper mapper;

    LdapSyncProfiles(LdapSyncProperties settings, EnterpriseLdapConnectionService login, ObjectMapper mapper) {
        this.settings = settings;
        this.login = login;
        this.mapper = mapper;
    }

    List<Template> templates(String org) {
        if (!settings.enabled()) return List.of();
        return settings.profiles().entrySet().stream().filter(e -> org.equals(e.getValue().organizationId()))
                .sorted(java.util.Map.Entry.comparingByKey()).map(e -> {
                    Approval a = e.getValue();
                    return new Template(e.getKey(), a.type().name(), a.authority(), a.url(), a.baseDn(), a.groupBaseDn(),
                            a.loginAttributes(), a.profileAttributes(), a.memberAttributes(), a.stableAttribute(),
                            a.groupIdAttribute(), a.disableAttribute() != null, a.loginConnectionId(), a.disableAttribute());
                }).toList();
    }

    Approval approved(String org, String key) {
        Approval a = settings.profiles().get(key);
        return settings.enabled() && a != null && org.equals(a.organizationId()) ? a : null;
    }

    String identity(Approval a) {
        return digest(List.of(a.authority(), a.type(), a.stableAttribute(), a.userClass(),
                String.valueOf(a.groupIdAttribute()), String.valueOf(a.loginConnectionId())));
    }

    String pair(Approval a) {
        if (a.loginConnectionId() == null) return null;
        try {
            var cfg = login.requireActive(a.organizationId(), a.loginConnectionId()).configuration();
            if (cfg.directoryType() != a.type() || !a.authority().equals(cfg.authority())) return null;
            if (a.type() == LdapDirectoryType.CUSTOM && (!a.stableAttribute().equals(cfg.stableAttribute())
                    || !a.userClass().equals(cfg.userClass()))) return null;
            return a.loginConnectionId();
        } catch (DomainNotFoundException inactive) {
            return null;
        }
    }

    LdapSyncProfile resolve(Approval a, Config c) {
        try {
            var connection = new LdapConnectionConfiguration(a.authority(), a.url(), a.type(), c.baseDn(),
                    c.loginAttribute(), c.bindDn());
            String groups = optional(c.groupBaseDn());
            if (!within(connection.baseDn(), a.baseDn()) || !a.loginAttributes().contains(c.loginAttribute())
                    || (groups != null && (!within(groups, a.groupBaseDn()) || c.memberAttribute() == null
                    || !a.memberAttributes().contains(c.memberAttribute())))) throw invalid();
            return new LdapSyncProfile(connection, a.stableAttribute(), a.userClass(), field(a, c.displayAttribute()),
                    field(a, c.emailAttribute()), field(a, c.departmentAttribute()), field(a, c.employeeNumberAttribute()),
                    groups, a.groupClass(), a.groupIdAttribute(), groups == null ? null : c.memberAttribute(),
                    a.disableAttribute(), a.disableValue(), settings.pageSize(), settings.maxPages(), settings.maxUsers(),
                    settings.maxGroups(), settings.maxEdges());
        } catch (LDAPException | LdapDirectoryException | IllegalArgumentException rejected) {
            throw invalid();
        }
    }

    private static boolean within(String base, String root) throws LDAPException {
        return root != null && !root.isBlank() && new DN(base).isDescendantOf(new DN(root), true);
    }

    private static String optional(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String field(Approval a, String name) {
        if (optional(name) == null) return null;
        if (!a.profileAttributes().contains(name)) throw invalid();
        return name;
    }

    static DomainBadRequestException invalid() {
        return new DomainBadRequestException("error.ldapSync.invalid");
    }

    String digest(Object value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(value)));
        } catch (JsonProcessingException | NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Cannot fingerprint directory data");
        }
    }
}
