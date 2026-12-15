package com.iflytek.skillhub.auth.connection.ldap;

import com.iflytek.skillhub.auth.federation.core.SubjectType;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

public enum LdapDirectoryType {
    OPENLDAP("uid", "ldap_entry_uuid"),
    ACTIVE_DIRECTORY("sAMAccountName", "ad_object_guid"),
    AUTHENTIK("cn", "ldap_authentik_uid"),
    CUSTOM(null, "ldap_custom_id");

    public static final Set<String> SUBJECT_TYPES = Arrays.stream(values())
            .map(type -> type.subjectType().value())
            .collect(Collectors.toUnmodifiableSet());

    private final String defaultLoginAttribute;
    private final SubjectType subjectType;

    LdapDirectoryType(String defaultLoginAttribute, String subjectType) {
        this.defaultLoginAttribute = defaultLoginAttribute;
        this.subjectType = new SubjectType(subjectType);
    }

    String defaultLoginAttribute() {
        return defaultLoginAttribute;
    }

    public SubjectType subjectType() {
        return subjectType;
    }
}
