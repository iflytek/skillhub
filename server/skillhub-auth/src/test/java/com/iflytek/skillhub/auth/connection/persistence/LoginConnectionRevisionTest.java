package com.iflytek.skillhub.auth.connection.persistence;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.skillhub.auth.connection.cas.CasConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.dingtalk.DingTalkConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.oidc.OidcConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.saml.SamlConnectionConfiguration;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import java.util.List;
import org.junit.jupiter.api.Test;

class LoginConnectionRevisionTest {

    private static final OidcConnectionConfiguration OIDC =
            new OidcConnectionConfiguration("https://idp.example.test", "client");
    private static final CasConnectionConfiguration CAS =
            new CasConnectionConfiguration("directory", "https://cas.example.test/app",
                    CasConnectionConfiguration.Version.CAS_3_0, null);
    private static final SamlConnectionConfiguration SAML =
            new SamlConnectionConfiguration("issuer", "https://sso.example.test/saml", List.of("cert"), null, "sp-cert");
    private static final DingTalkConnectionConfiguration DINGTALK =
            new DingTalkConnectionConfiguration("dingabcd1234", null, null, null, null, null);

    @Test
    void requiresExactlyOneProtocolConfiguration() {
        assertThatThrownBy(() -> LoginConnectionRevision.validateProtocolConfiguration(
                null, null, null, null, null, null, null, null, null))
                .isInstanceOf(DomainConflictException.class)
                .hasMessage("error.loginConnection.revision.invalidProtocolConfiguration");
        assertThatThrownBy(() -> LoginConnectionRevision.validateProtocolConfiguration(
                OIDC, null, null, null, null, DINGTALK, null, null, null))
                .isInstanceOf(DomainConflictException.class)
                .hasMessage("error.loginConnection.revision.invalidProtocolConfiguration");
        assertThatCode(() -> LoginConnectionRevision.validateProtocolConfiguration(
                null, null, null, null, null, DINGTALK, null, null, null)).doesNotThrowAnyException();
    }

    @Test
    void enforcesSecretBindingRulesInTheApplicationLayer() {
        assertThatThrownBy(() -> LoginConnectionRevision.validateProtocolConfiguration(
                null, null, CAS, null, null, null, null, null, 1L))
                .isInstanceOf(DomainConflictException.class)
                .hasMessage("error.loginConnection.revision.invalidSecretBinding");
        assertThatThrownBy(() -> LoginConnectionRevision.validateProtocolConfiguration(
                null, null, null, SAML, null, null, null, null, null))
                .isInstanceOf(DomainConflictException.class)
                .hasMessage("error.loginConnection.revision.invalidSecretBinding");
        assertThatCode(() -> LoginConnectionRevision.validateProtocolConfiguration(
                null, null, CAS, null, null, null, null, null, null)).doesNotThrowAnyException();
        assertThatCode(() -> LoginConnectionRevision.validateProtocolConfiguration(
                null, null, null, SAML, null, null, null, null, 1L)).doesNotThrowAnyException();
    }

    @Test
    void requiresProtocolConfigurationToSerializeAsAJsonObject() {
        assertThatThrownBy(() -> LoginConnectionRevision.validateProtocolConfiguration(
                "not-an-object", null, null, null, null, null, null, null, null))
                .isInstanceOf(DomainConflictException.class)
                .hasMessage("error.loginConnection.revision.invalidProtocolConfiguration");
    }
}
