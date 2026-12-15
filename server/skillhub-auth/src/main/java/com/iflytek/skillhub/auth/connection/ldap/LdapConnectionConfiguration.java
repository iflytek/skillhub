package com.iflytek.skillhub.auth.connection.ldap;

import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Diagnostic.LDAP_BASE;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Reason.INVALID_CONFIGURATION;

import com.iflytek.skillhub.auth.connection.core.LoginConnectionRuntimeConfig;
import com.unboundid.ldap.sdk.DN;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.RDN;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;

/** Validated LDAP revision configuration. Bind credentials are supplied separately at runtime. */
public record LdapConnectionConfiguration(
        String authority,
        String url,
        LdapDirectoryType directoryType,
        String baseDn,
        String loginAttribute,
        String bindDn,
        String stableAttribute,
        String userClass
) implements LoginConnectionRuntimeConfig {
    private static final Pattern AUTHORITY = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
    private static final Pattern ATTRIBUTE = Pattern.compile("[A-Za-z][A-Za-z0-9-]{0,63}");
    private static final int MAX_DN_LENGTH = 4096;
    private static final RDN AUTHENTIK_USERS = new RDN("ou", "users");

    public LdapConnectionConfiguration(String authority, String url, LdapDirectoryType directoryType,
                                       String baseDn, String loginAttribute, String bindDn) {
        this(authority, url, directoryType, baseDn, loginAttribute, bindDn, null, null);
    }

    public LdapConnectionConfiguration {
        authority = validateAuthority(authority);
        url = normalizeEndpoint(url);
        if (directoryType == null) {
            throw new LdapDirectoryException(INVALID_CONFIGURATION);
        }
        DN base = validateDn(baseDn);
        baseDn = base.toString();
        bindDn = validateDn(bindDn).toString();
        if (directoryType == LdapDirectoryType.AUTHENTIK) {
            if (!AUTHENTIK_USERS.equals(base.getRDN()) || base.getRDNs().length < 2) {
                throw new LdapDirectoryException(INVALID_CONFIGURATION, LDAP_BASE);
            }
            if (loginAttribute != null && !loginAttribute.isBlank()
                    && !directoryType.defaultLoginAttribute().equalsIgnoreCase(loginAttribute.strip())) {
                throw new LdapDirectoryException(INVALID_CONFIGURATION);
            }
            loginAttribute = directoryType.defaultLoginAttribute();
        } else {
            loginAttribute = loginAttribute == null || loginAttribute.isBlank()
                    ? directoryType.defaultLoginAttribute() : loginAttribute.strip();
            validateAttribute(loginAttribute);
        }
        // Login revisions pin the approved identity rule. Directory-only configurations
        // carry it in the separate sync profile instead.
        if (stableAttribute != null || userClass != null) {
            if (directoryType != LdapDirectoryType.CUSTOM) {
                throw new LdapDirectoryException(INVALID_CONFIGURATION);
            }
            LdapSyncProfile.validateCustomRule(stableAttribute, userClass, loginAttribute);
        }
    }

    static void validateAttribute(String name) {
        if (name == null || !ATTRIBUTE.matcher(name).matches()) {
            throw new LdapDirectoryException(INVALID_CONFIGURATION);
        }
    }

    static String validateAuthority(String authority) {
        if (authority == null || !AUTHORITY.matcher(authority).matches()) {
            throw new LdapDirectoryException(INVALID_CONFIGURATION);
        }
        return authority;
    }

    static String normalizeEndpoint(String value) {
        if (value == null || value.length() > 300) {
            throw new LdapDirectoryException(INVALID_CONFIGURATION);
        }
        URI uri;
        try {
            uri = new URI(value).parseServerAuthority();
        } catch (URISyntaxException exception) {
            throw new LdapDirectoryException(INVALID_CONFIGURATION);
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        String path = uri.getRawPath();
        int port = uri.getPort();
        if ((!"ldaps".equalsIgnoreCase(scheme) && !"ldap".equalsIgnoreCase(scheme))
                || host == null || host.length() > 253 || host.endsWith(".") || host.contains("%")
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || (!"".equals(path) && !"/".equals(path))
                || port == 0 || port > 65535
                || !uri.getRawAuthority().equals(host + (port == -1 ? "" : ":" + port))) {
            throw new LdapDirectoryException(INVALID_CONFIGURATION);
        }
        if (port == -1) {
            port = "ldaps".equalsIgnoreCase(scheme) ? 636 : 389;
        }
        return scheme.toLowerCase(Locale.ROOT) + "://" + host.toLowerCase(Locale.ROOT) + ":" + port;
    }

    static DN validateDn(String value) {
        if (value == null || value.length() > MAX_DN_LENGTH || value.chars().anyMatch(Character::isISOControl)) {
            throw new LdapDirectoryException(INVALID_CONFIGURATION);
        }
        try {
            DN dn = new DN(value);
            if (!dn.isNullDN()) {
                return dn;
            }
        } catch (LDAPException exception) {
            throw new LdapDirectoryException(INVALID_CONFIGURATION);
        }
        throw new LdapDirectoryException(INVALID_CONFIGURATION);
    }

    @Override
    public String toString() {
        return "LdapConnectionConfiguration[redacted]";
    }
}
