package com.iflytek.skillhub.auth.connection.ldap;

/** Directory identity facts. The optional email is an unverified directory assertion. */
public record LdapDirectoryIdentity(String subject, String loginName, String displayName, String email) {
    @Override
    public String toString() {
        return "LdapDirectoryIdentity[redacted]";
    }
}
