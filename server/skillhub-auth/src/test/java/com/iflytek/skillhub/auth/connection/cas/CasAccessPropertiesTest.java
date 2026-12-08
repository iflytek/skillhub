package com.iflytek.skillhub.auth.connection.cas;

import static com.iflytek.skillhub.auth.connection.cas.CasConnectionConfiguration.Version.CAS_2_0;
import static com.iflytek.skillhub.auth.connection.cas.CasConnectionConfiguration.Version.CAS_3_0;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_CONFIGURATION;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_SUBJECT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class CasAccessPropertiesTest {
    private static final String HANDLE = "public_1234";
    private static final String PREFIX = "skillhub.auth.enterprise.cas";

    @Test
    void bindsBothDeploymentApprovalSourcesAndKeepsThePublicWebSubpath() {
        var source = new MapConfigurationPropertySource(Map.of(
                PREFIX + ".enabled", "true",
                PREFIX + ".self-link-enabled", "true",
                PREFIX + ".allowed-organizations", "pilot,other-pilot",
                PREFIX + ".approved-endpoints[employee][0]", "HTTPS://CAS.Example:443/sso/",
                PREFIX + ".approved-endpoint-entries", "employee=https://other.example/tenant=pilot,vendor=https://vendor.example",
                PREFIX + ".public-base-url", "HTTPS://APP.Example:443/skills/hub/"));
        var props = new Binder(source).bind(PREFIX, Bindable.of(CasAccessProperties.class)).get();

        assertThat(props.isSelfLinkEnabled()).isTrue();
        assertThat(props.allowsOrganization("pilot")).isTrue();
        assertThat(props.allowsOrganization("unapproved")).isFalse();
        assertThat(props.callbackUri(HANDLE)).hasToString("https://app.example/skills/hub/api/v1/auth/enterprise/cas/public_1234/callback");
        assertThat(props.callbackBasePath()).isEqualTo("/skills/hub");
        assertThatCode(() -> props.validateApproval(connection("employee", "https://cas.example/sso"))).doesNotThrowAnyException();
        assertThatCode(() -> props.validateApproval(connection("employee", "https://other.example/tenant=pilot"))).doesNotThrowAnyException();
        assertThatCode(() -> props.validateApproval(connection("vendor", "https://vendor.example"))).doesNotThrowAnyException();

        props.setApprovedEndpointEntries(Set.of());
        assertThatCode(() -> props.validateApproval(connection("employee", "https://cas.example/sso"))).doesNotThrowAnyException();
        assertInvalidConfiguration(() -> props.validateApproval(connection("vendor", "https://vendor.example")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "https://cas.example", "https://cas.example:8443/sso", "https://cas.example/sso/tenant", "https://cas.example/sso-extra",
        "https://cas.example/SSO", "https://cas.example.evil/sso", "https://cas-other.example/sso"
    })
    void limitsApprovalToTheExactCanonicalBase(String rejected) {
        var props = enabledProperties();
        props.setApprovedEndpoints(Map.of("employee", Set.of("https://cas.example/sso/")));

        assertInvalidConfiguration(() -> props.validateApproval(connection("employee", rejected)));
        assertInvalidConfiguration(() -> props.validateApproval(connection("other", "https://cas.example/sso")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "https://cas.example/sso/..", "https://cas.example/sso//tenant", "https://cas.example/sso%2Ftenant",
        "https://cas.example/%2e%2e/", "https://cas.example/sso;tenant", "https://name@cas.example/sso",
        "https://cas.example/sso?x=y", "https://cas.example/sso#fragment", "https://cas.example./sso",
        "https://cas.example:/sso", "https://cas.example:0/sso", "https://cas.example:65536/sso",
        "http://cas.example/sso", "http://127.0.0.2/sso", "//cas.example/sso"
    })
    void rejectsAmbiguousOrInsecureUrlSyntax(String url) {
        assertInvalidConfiguration(() -> connection("employee", url));
        var props = enabledProperties();
        props.setPublicBaseUrl(url);
        assertInvalidConfiguration(() -> props.callbackUri(HANDLE));
    }

    @Test
    void requiresLoopbackOptInForCleartextAndRejectsMalformedHandles() {
        var props = new CasAccessProperties();
        props.setAllowedOrganizations(Set.of("pilot"));
        props.setApprovedEndpoints(Map.of("employee", Set.of("http://127.0.0.1:8080/cas")));
        var configuration = connection("employee", "http://127.0.0.1:8080/cas");
        assertThat(props.allowsOrganization("pilot")).isFalse();
        assertThat(props.callbackBasePath()).isEmpty();
        assertInvalidConfiguration(() -> props.callbackUri(HANDLE));

        props.setEnabled(true);
        props.setPublicBaseUrl("http://localhost:5173/workspace/");
        assertInvalidConfiguration(() -> props.validateApproval(configuration));
        assertInvalidConfiguration(() -> props.callbackUri(HANDLE));
        props.setAllowInsecureLoopback(true);

        assertThat(props.callbackUri(HANDLE)).hasToString("http://localhost:5173/workspace/api/v1/auth/enterprise/cas/public_1234/callback");
        assertThatCode(() -> props.validateApproval(configuration)).doesNotThrowAnyException();
        assertInvalidConfiguration(() -> props.callbackUri("../another"));
        assertInvalidConfiguration(() -> props.callbackUri(HANDLE + "?state=changed"));
        assertInvalidConfiguration(() -> props.callbackUri(" " + HANDLE));
        assertInvalidConfiguration(() -> props.setApprovedEndpointEntries(Set.of("employee")));
        assertInvalidConfiguration(() -> props.setApprovedEndpointEntries(Set.of("=https://cas.example")));
        assertInvalidConfiguration(() -> props.setApprovedEndpointEntries(Set.of("employee=")));
    }

    @Test
    void validatesTheExactSubjectWithoutTrimmingOrCaseFolding() {
        assertThat(CasConnectionConfiguration.validateSubject("王 Alice  Ω")).isEqualTo("王 Alice  Ω");
        for (String invalid : new String[] {null, "", "alice ", "\u00a0alice", "alice\u200b", "Al" + (char) 0 + "ice", "a".repeat(1025)}) {
            assertThatExceptionOfType(CasProtocolException.class)
                    .isThrownBy(() -> CasConnectionConfiguration.validateSubject(invalid))
                    .extracting(CasProtocolException::reason).isEqualTo(INVALID_SUBJECT);
        }
        assertInvalidConfiguration(() -> new CasConnectionConfiguration("employee", "https://cas.example", CAS_2_0, "id"));
        assertInvalidConfiguration(() -> new CasConnectionConfiguration("employee", "https://cas.example", CAS_3_0, ""));
    }

    private static CasAccessProperties enabledProperties() {
        var props = new CasAccessProperties();
        props.setEnabled(true);
        props.setPublicBaseUrl("https://app.example");
        return props;
    }

    private static CasConnectionConfiguration connection(String authority, String endpoint) {
        return new CasConnectionConfiguration(authority, endpoint, CAS_3_0, null);
    }

    private static void assertInvalidConfiguration(Runnable operation) {
        assertThatExceptionOfType(CasProtocolException.class).isThrownBy(operation::run)
                .extracting(CasProtocolException::reason).isEqualTo(INVALID_CONFIGURATION);
    }
}
