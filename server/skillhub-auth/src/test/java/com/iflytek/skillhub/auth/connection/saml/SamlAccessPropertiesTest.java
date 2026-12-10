package com.iflytek.skillhub.auth.connection.saml;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SamlAccessPropertiesTest {
    @Test
    void approvesOnlyExplicitPilotAndExactHttpsEndpointAndRetainsDeploymentSubpath() {
        var settings = new SamlAccessProperties();
        settings.setAllowedOrganizations(Set.of("finance"));
        assertThat(settings.allowsOrganization("finance")).isFalse();
        settings.setEnabled(true);
        assertThat(settings.allowsOrganization("finance")).isTrue();
        assertThat(settings.allowsOrganization("other")).isFalse();
        settings.setPublicBaseUrl("https://hub.example.test:8443/registry/");
        assertThat(settings.publicBasePath()).isEqualTo("/registry");
        assertThat(settings.acsUrl("finance-handle"))
                .isEqualTo("https://hub.example.test:8443/registry/api/v1/auth/enterprise/saml/finance-handle/acs");
        assertThat(settings.spEntityId("finance-handle")).isNotEqualTo(settings.spEntityId("payroll-handle"));
        settings.setApprovedEndpoints(Set.of("https://idp.example.test/finance"));
        settings.requireApprovedEndpoint("https://idp.example.test/finance");
        assertThatThrownBy(() -> settings.requireApprovedEndpoint("https://idp.example.test/payroll"))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "http://localhost", "https://hub.test/app?org=finance", "https://hub.test/app#fragment",
            "https://hub.test/app/../other", "https://hub.test/app%2Fother", "https://example@hub.test"})
    void rejectsAmbiguousPublicAddress(String base) {
        var settings = new SamlAccessProperties();
        settings.setPublicBaseUrl(base);
        assertThatThrownBy(() -> settings.spEntityId("finance-handle")).isInstanceOf(DomainBadRequestException.class);
    }
}
