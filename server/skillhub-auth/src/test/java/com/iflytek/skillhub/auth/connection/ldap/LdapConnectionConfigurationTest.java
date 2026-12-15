package com.iflytek.skillhub.auth.connection.ldap;

import static com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException.Reason.INVALID_CONFIGURATION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class LdapConnectionConfigurationTest {
    private static final String BASE_DN = "ou=people,dc=example,dc=org";
    private static final String USERS_DN = "ou=users,dc=example,dc=org";
    private static final String BIND_DN = "cn=reader,dc=example,dc=org";

    @Test
    void normalizesTransportPortsHostCaseAndDirectoryDefaults() {
        LdapConnectionConfiguration openLdap = configuration("company.global", "LDAPS://OpenLDAP.Example/",
                LdapDirectoryType.OPENLDAP, null);
        LdapConnectionConfiguration activeDirectory = configuration("company.global", "ldap://ad.example",
                LdapDirectoryType.ACTIVE_DIRECTORY, " ");

        assertThat(openLdap.url()).isEqualTo("ldaps://openldap.example:636");
        assertThat(openLdap.loginAttribute()).isEqualTo("uid");
        assertThat(activeDirectory.url()).isEqualTo("ldap://ad.example:389");
        assertThat(activeDirectory.loginAttribute()).isEqualTo("sAMAccountName");
        assertThat(configuration("company.global", "ldaps://[fd00::1]:1636",
                LdapDirectoryType.ACTIVE_DIRECTORY, "userPrincipalName").loginAttribute())
                .isEqualTo("userPrincipalName");
        assertThat(openLdap.toString()).doesNotContain(openLdap.url(), BIND_DN, BASE_DN);
    }

    @Test
    void authentikUsesOnlyCnAndAParsedUsersRoot() {
        var defaults = new LdapConnectionConfiguration("company", "ldaps://directory.example",
                LdapDirectoryType.AUTHENTIK, USERS_DN, null, BIND_DN);
        var explicit = new LdapConnectionConfiguration("company", "ldaps://directory.example",
                LdapDirectoryType.AUTHENTIK, "OU=Users,ou=company,dc=org", " CN ", BIND_DN);
        assertThat(defaults.loginAttribute()).isEqualTo("cn");
        assertThat(explicit.loginAttribute()).isEqualTo("cn");
        assertThatThrownBy(() -> new LdapConnectionConfiguration("company", "ldaps://directory.example",
                LdapDirectoryType.AUTHENTIK, USERS_DN, "uid", BIND_DN))
                .isInstanceOfSatisfying(LdapDirectoryException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(INVALID_CONFIGURATION));
    }

    @ParameterizedTest
    @ValueSource(strings = {"dc=example,dc=org", "ou=users", "ou=groups,dc=org", "ou=virtual-groups,dc=org",
            "ou=users+cn=other,dc=org", "ou=users\\,dc=org", "cn=alice,ou=users,dc=org"})
    void rejectsRootsOtherThanTheFullAuthentikUsersSubtree(String root) {
        assertThatThrownBy(() -> new LdapConnectionConfiguration("company", "ldaps://directory.example",
                LdapDirectoryType.AUTHENTIK, root, null, BIND_DN))
                .isInstanceOfSatisfying(LdapDirectoryException.class, failure -> {
                    assertThat(failure.reason()).isEqualTo(INVALID_CONFIGURATION);
                    assertThat(failure.diagnosticCode()).isEqualTo("LDAP_BASE");
                });
    }

    @Test
    void requiresBothEndpointAndAuthentikApprovalForEachAuthorityAndRotation() {
        String prefix = "skillhub.auth.enterprise.ldap";
        String current = "ldaps://directory.example";
        String next = "ldaps://next.example";
        var configured = new Binder(new MapConfigurationPropertySource(Map.of(
                prefix + ".enabled", "true",
                prefix + ".approved-endpoints[company.global][0]", current,
                prefix + ".approved-endpoints[company.global][1]", next,
                prefix + ".approved-endpoints[other][0]", current,
                prefix + ".approved-authentik-endpoints[company.global][0]", "LDAPS://Directory.Example/",
                prefix + ".approved-authentik-endpoints[company.global][1]", "ldap://next.example")))
                .bind(prefix, Bindable.of(LdapAccessProperties.class)).get();
        var existing = new LdapConnectionConfiguration("company.global", current,
                LdapDirectoryType.AUTHENTIK, USERS_DN, null, BIND_DN);
        var rotated = new LdapConnectionConfiguration("company.global", next,
                LdapDirectoryType.AUTHENTIK, USERS_DN, null, BIND_DN);
        configured.validateApproval(existing);
        configured.validateApproval(configuration("other", current, LdapDirectoryType.ACTIVE_DIRECTORY, "mail"));
        assertAuthentikRejected(configured, new LdapConnectionConfiguration("other", current,
                LdapDirectoryType.AUTHENTIK, USERS_DN, null, BIND_DN));
        assertAuthentikRejected(configured, rotated);
        assertAuthentikRejected(configured, new LdapConnectionConfiguration("company.global", "ldap://next.example",
                LdapDirectoryType.AUTHENTIK, USERS_DN, null, BIND_DN));
        configured.setApprovedAuthentikEndpoints(Map.of("company.global", List.of(current, next)));
        configured.validateApproval(rotated);
        configured.validateApproval(existing);
        configured.setApprovedEndpoints(Map.of("company.global", Set.of(next)));
        assertAuthentikRejected(configured, existing);
        configured.setEnabled(false);
        assertAuthentikRejected(configured, rotated);
    }

    private static void assertAuthentikRejected(LdapAccessProperties properties, LdapConnectionConfiguration config) {
        assertThatThrownBy(() -> properties.validateApproval(config))
                .isInstanceOfSatisfying(LdapDirectoryException.class, failure -> {
                    assertThat(failure.reason()).isEqualTo(INVALID_CONFIGURATION);
                    assertThat(failure.diagnosticCode()).isEqualTo("LDAP_TARGET");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "https://directory.example", "ldap:directory.example", "ldap:///", "ldap://dir:0", "ldaps://dir:65536",
        "ldaps://dir:", "ldaps://dir:-1", "ldaps://dir:foo", "ldap://reader:secret@dir.example",
        "ldap://dir.example/dc=example", "ldap://dir.example/%2f", "ldap://dir.example?bind=secret",
        "ldap://dir.example#other", "ldap://dir.example.", "ldap://[fe80::1%25eth0]", "ldap://directory%2eexample"
    })
    void rejectsUnsupportedOrCredentialBearingEndpoints(String endpoint) {
        assertThatThrownBy(() -> configuration("company", endpoint, LdapDirectoryType.OPENLDAP, null))
                .isInstanceOfSatisfying(LdapDirectoryException.class, failure -> {
                    assertThat(failure.reason()).isEqualTo(INVALID_CONFIGURATION);
                    assertThat(failure.getMessage()).isEqualTo("INVALID_CONFIGURATION");
                    assertThat(failure.getCause()).isNull();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"uid=*", "uid)(objectClass=*", "1.2.3", "uid;binary", "*", "uid.member"})
    void rejectsFilterSyntaxInConfiguredAttribute(String attribute) {
        assertThatThrownBy(() -> configuration("company", "ldaps://directory.example",
                LdapDirectoryType.OPENLDAP, attribute))
                .isInstanceOfSatisfying(LdapDirectoryException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(INVALID_CONFIGURATION));
    }

    @Test
    void rejectsEmptySearchRootAndNonDnServicePrincipal() {
        assertThatThrownBy(() -> new LdapConnectionConfiguration("company", "ldaps://directory.example",
                LdapDirectoryType.OPENLDAP, "", null, BIND_DN))
                .isInstanceOfSatisfying(LdapDirectoryException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(INVALID_CONFIGURATION));
        assertThatThrownBy(() -> new LdapConnectionConfiguration("company", "ldaps://directory.example",
                LdapDirectoryType.ACTIVE_DIRECTORY, BASE_DN, null, "reader@directory.example"))
                .isInstanceOfSatisfying(LdapDirectoryException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(INVALID_CONFIGURATION));
        assertThatThrownBy(() -> configuration("company:other", "ldaps://directory.example",
                LdapDirectoryType.OPENLDAP, null))
                .isInstanceOfSatisfying(LdapDirectoryException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(INVALID_CONFIGURATION));
    }

    @Test
    void deploymentApprovalBindsExactOrganizationAndAuthorityEndpoint() {
        LdapConnectionConfiguration approved = configuration("company.global", "LDAPS://Directory.Example/",
                LdapDirectoryType.OPENLDAP, null);
        LdapAccessProperties defaults = new LdapAccessProperties();
        assertThat(defaults.allowsOrganization("example")).isFalse();
        assertThat(defaults.isSelfLinkEnabled()).isFalse();
        assertThatThrownBy(() -> defaults.validateApproval(approved))
                .isInstanceOfSatisfying(LdapDirectoryException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(INVALID_CONFIGURATION));

        Binder binder = new Binder(new MapConfigurationPropertySource(Map.of(
                "skillhub.auth.enterprise.ldap.enabled", "true",
                "skillhub.auth.enterprise.ldap.self-link-enabled", "true",
                "skillhub.auth.enterprise.ldap.allowed-organizations[0]", "example",
                "skillhub.auth.enterprise.ldap.approved-endpoints[company.global][0]", "ldaps://directory.example")));
        LdapAccessProperties configured = binder.bind("skillhub.auth.enterprise.ldap",
                Bindable.of(LdapAccessProperties.class)).get();
        assertThat(configured.allowsOrganization("example")).isTrue();
        assertThat(configured.allowsOrganization("Example")).isFalse();
        assertThat(configured.allowsOrganization("example-other")).isFalse();
        assertThat(configured.isSelfLinkEnabled()).isTrue();
        configured.validateApproval(approved);

        assertEndpointRejected(configured, "another", "ldaps://directory.example");
        assertEndpointRejected(configured, "company.global", "ldap://directory.example:636");
        assertEndpointRejected(configured, "company.global", "ldaps://directory.example:1636");
        assertEndpointRejected(configured, "company.global", "ldaps://directory.example.other");
        configured.setEnabled(false);
        assertThat(configured.allowsOrganization("example")).isFalse();
        assertEndpointRejected(configured, "company.global", "ldaps://directory.example");
    }

    @Test
    void customLoginPinsTheDeployedRuleAndRejectsTenantEndpointAndSubtreeChanges() {
        String prefix = "skillhub.auth.enterprise.ldap";
        String profile = prefix + ".approved-custom-profiles[company.global].";
        String url = "ldaps://directory.example";
        var configured = new Binder(new MapConfigurationPropertySource(Map.of(
                prefix + ".enabled", "true", prefix + ".allowed-organizations[0]", "corp",
                prefix + ".allowed-organizations[1]", "other", prefix + ".approved-endpoints[company.global][0]", url,
                profile + "organization", "corp", profile + "url", url, profile + "base-dn", BASE_DN,
                profile + "login-attributes[0]", "staffLogin", profile + "user-class", "employee",
                profile + "stable-attribute", "personKey")))
                .bind(prefix, Bindable.of(LdapAccessProperties.class)).get();
        var approved = configured.loginConfiguration("company.global", url, LdapDirectoryType.CUSTOM,
                "ou=west," + BASE_DN, "staffLogin", BIND_DN);
        configured.validateApproval(approved, "corp");
        assertThat(approved.stableAttribute()).isEqualTo("personKey");
        assertThat(approved.userClass()).isEqualTo("employee");
        assertThatThrownBy(() -> configured.validateApproval(approved, "other")).isInstanceOf(LdapDirectoryException.class);
        assertThatThrownBy(() -> configured.validateApproval(new LdapConnectionConfiguration("company.global", url,
                LdapDirectoryType.CUSTOM, USERS_DN, "staffLogin", BIND_DN, "personKey", "employee")))
                .isInstanceOf(LdapDirectoryException.class);
        assertThatThrownBy(() -> configured.validateApproval(new LdapConnectionConfiguration("company.global", url,
                LdapDirectoryType.CUSTOM, BASE_DN, "mail", BIND_DN, "personKey", "employee")))
                .isInstanceOf(LdapDirectoryException.class);
        assertEndpointRejected(configured, "company.global", url);
        configured.setApprovedCustomProfiles(Map.of("company.global", new LdapAccessProperties.CustomProfile(
                "corp", url, BASE_DN, List.of("staffLogin"), "employee", "otherKey")));
        assertThatThrownBy(() -> configured.validateApproval(approved)).isInstanceOf(LdapDirectoryException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"mail", "uid", "CN", "distinguishedName", "staffLogin", "userPassword", "uid)(cn=*"})
    void customStableAttributeCannotBeMutableOrAnExpression(String stable) {
        assertThatThrownBy(() -> new LdapAccessProperties.CustomProfile("corp", "ldaps://directory.example", BASE_DN,
                List.of("staffLogin"), "employee", stable)).isInstanceOf(LdapDirectoryException.class);
    }

    @Test
    void rejectsProfilesThatChangeBuiltInIdentityAndDisableRules() {
        var ad = configuration("company", "ldap://ad.example", LdapDirectoryType.ACTIVE_DIRECTORY, null);
        assertThatThrownBy(() -> new LdapSyncProfile(ad, "employeeId", "user", null, null, null, null,
                null, null, null, null, null, null, 5, 1, 5, 0, 0)).isInstanceOf(LdapDirectoryException.class);
        assertThatThrownBy(() -> new LdapSyncProfile(ad, "objectGUID", "user", null, null, null, null,
                null, null, null, null, "lockoutTime", "1", 5, 1, 5, 0, 0)).isInstanceOf(LdapDirectoryException.class);
        assertThatThrownBy(() -> new LdapSyncProfile(ad, "objectGUID", "user", null, null, null, null,
                BASE_DN, "group", "objectGUID", "memberUid", null, null, 5, 2, 5, 3, 10))
                .isInstanceOf(LdapDirectoryException.class);
        var custom = configuration("company", "ldap://staff.example", LdapDirectoryType.CUSTOM, "staffLogin");
        assertThatThrownBy(() -> new LdapSyncProfile(custom, "staffKey", "employee", "staffKey", null, null, null,
                null, null, null, null, null, null, 5, 1, 5, 0, 0)).isInstanceOf(LdapDirectoryException.class);
        assertThatThrownBy(() -> new LdapSyncProfile(custom, "staffKey", "employee", null, null, null, null,
                BASE_DN, "group", "cn", "member", null, null, 5, 2, 5, 3, 10)).isInstanceOf(LdapDirectoryException.class);
        assertThatThrownBy(() -> new LdapSyncProfile(custom, "staffKey", "employee", null, null, null, null,
                null, null, null, null, "staffLogin", "off", 5, 1, 5, 0, 0)).isInstanceOf(LdapDirectoryException.class);
    }

    private static void assertEndpointRejected(LdapAccessProperties properties, String authority, String endpoint) {
        LdapConnectionConfiguration configuration = configuration(authority, endpoint, LdapDirectoryType.OPENLDAP, null);
        assertThatThrownBy(() -> properties.validateApproval(configuration))
                .isInstanceOfSatisfying(LdapDirectoryException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(INVALID_CONFIGURATION));
    }

    private static LdapConnectionConfiguration configuration(
            String authority, String endpoint, LdapDirectoryType directoryType, String attribute) {
        return new LdapConnectionConfiguration(authority, endpoint, directoryType, BASE_DN, attribute, BIND_DN);
    }
}
