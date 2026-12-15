package com.iflytek.skillhub.auth.connection.ldap;

import static com.iflytek.skillhub.auth.connection.ldap.LdapConnectionConfiguration.validateAttribute;
import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Reason.INVALID_CONFIGURATION;

import java.util.Locale;
import java.util.Set;

/** Deployment-approved schema and bounds for a directory-only read. */
public record LdapSyncProfile(LdapConnectionConfiguration connection, String stableAttribute, String userClass,
                              String displayAttribute, String emailAttribute, String departmentAttribute,
                              String employeeNumberAttribute, String groupBaseDn, String groupClass,
                              String groupIdAttribute, String memberAttribute, String disabledAttribute,
                              String disabledValue, int pageSize, int maxPages, int maxUsers, int maxGroups,
                              int maxEdges) {
    private static final Set<String> MUTABLE = Set.of("dn", "distinguishedname", "entrydn", "rdn", "name", "cn",
            "displayname", "groupname", "samaccountname", "userprincipalname", "mail", "email", "emailaddress",
            "uid", "username", "login", "loginname", "ou", "sn", "givenname", "employeenumber", "department",
            "member", "uniquemember", "memberuid", "memberof", "objectclass");
    private static final Set<String> MEMBERS = Set.of("member", "uniquemember", "memberuid");

    public LdapSyncProfile {
        require(connection != null && pageSize > 0 && maxPages > 0 && maxUsers > 0 && maxGroups >= 0 && maxEdges >= 0);
        String login = connection.loginAttribute();
        var type = connection.directoryType();
        checkField(login);
        validateAttribute(stableAttribute);
        require(!stableAttribute.equalsIgnoreCase(login));
        switch (type) {
            case OPENLDAP -> {
                require("entryUUID".equalsIgnoreCase(stableAttribute));
                validateAttribute(userClass);
            }
            case ACTIVE_DIRECTORY -> require("objectGUID".equalsIgnoreCase(stableAttribute)
                    && "user".equalsIgnoreCase(userClass));
            case AUTHENTIK -> require("uid".equalsIgnoreCase(stableAttribute)
                    && "goauthentik.io/ldap/user".equalsIgnoreCase(userClass));
            case CUSTOM -> {
                validateCustomRule(stableAttribute, userClass, login);
                require(connection.stableAttribute() == null || (stableAttribute.equalsIgnoreCase(connection.stableAttribute())
                        && userClass.equalsIgnoreCase(connection.userClass())));
            }
        }
        for (String field : new String[]{displayAttribute, emailAttribute, departmentAttribute, employeeNumberAttribute,
                disabledAttribute}) {
            if (field != null) {
                checkField(field);
                require(!stableAttribute.equalsIgnoreCase(field));
            }
        }
        require((disabledAttribute == null) == (disabledValue == null));
        if (disabledAttribute != null) {
            require(!disabledValue.isBlank() && disabledValue.length() <= 256
                    && disabledValue.chars().noneMatch(Character::isISOControl));
            if (type == LdapDirectoryType.ACTIVE_DIRECTORY) {
                require("userAccountControl".equalsIgnoreCase(disabledAttribute) && "ACCOUNTDISABLE".equals(disabledValue));
            } else {
                require(type == LdapDirectoryType.CUSTOM && !"userAccountControl".equalsIgnoreCase(disabledAttribute)
                        && !"ACCOUNTDISABLE".equals(disabledValue)
                        && !MUTABLE.contains(disabledAttribute.toLowerCase(Locale.ROOT))
                        && !disabledAttribute.equalsIgnoreCase(login) && !disabledAttribute.equalsIgnoreCase(displayAttribute)
                        && !disabledAttribute.equalsIgnoreCase(emailAttribute)
                        && !disabledAttribute.equalsIgnoreCase(departmentAttribute)
                        && !disabledAttribute.equalsIgnoreCase(employeeNumberAttribute));
            }
        }
        if (groupBaseDn != null) {
            groupBaseDn = LdapConnectionConfiguration.validateDn(groupBaseDn).toString();
            require(maxGroups > 0 && maxEdges > 0);
            validateAttribute(memberAttribute);
            require(MEMBERS.contains(memberAttribute.toLowerCase(Locale.ROOT)));
            if (type == LdapDirectoryType.AUTHENTIK) {
                require("goauthentik.io/ldap/group".equalsIgnoreCase(groupClass));
            } else {
                validateAttribute(groupClass);
            }
            require(!userClass.equalsIgnoreCase(groupClass));
            checkStableField(groupIdAttribute);
            require(!groupIdAttribute.equalsIgnoreCase(login));
            if (type == LdapDirectoryType.OPENLDAP) {
                require("entryUUID".equalsIgnoreCase(groupIdAttribute));
            } else if (type == LdapDirectoryType.ACTIVE_DIRECTORY) {
                require("objectGUID".equalsIgnoreCase(groupIdAttribute) && "group".equalsIgnoreCase(groupClass)
                        && "member".equalsIgnoreCase(memberAttribute));
            }
        }
    }

    public boolean groups() {
        return groupBaseDn != null;
    }

    public boolean supportsDisable() {
        return disabledAttribute != null;
    }

    static void validateCustomRule(String stable, String userClass, String login) {
        validateAttribute(userClass);
        checkField(login);
        checkStableField(stable);
        require(!stable.equalsIgnoreCase(login));
    }

    private static void checkStableField(String name) {
        checkField(name);
        require(!MUTABLE.contains(name.toLowerCase(Locale.ROOT)));
    }

    private static void checkField(String name) {
        validateAttribute(name);
        String lower = name.toLowerCase(Locale.ROOT);
        require(!lower.contains("password") && !lower.contains("secret") && !lower.contains("token")
                && !lower.startsWith("krb") && !lower.contains("userpkcs") && !lower.contains("privatekey")
                && !lower.endsWith("pwd") && !lower.endsWith("hash"));
    }

    private static void require(boolean condition) {
        if (!condition) {
            throw new LdapDirectoryException(INVALID_CONFIGURATION);
        }
    }
}
