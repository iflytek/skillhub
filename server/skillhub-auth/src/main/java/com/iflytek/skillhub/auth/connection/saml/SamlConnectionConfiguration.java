package com.iflytek.skillhub.auth.connection.saml;

import com.iflytek.skillhub.auth.connection.core.LoginConnectionRuntimeConfig;
import java.util.List;
import java.util.Objects;

/** Public SP material and the exact IdP trust selected for one immutable revision. */
public record SamlConnectionConfiguration(String issuer, String ssoUrl, List<String> idpCertificates,
        String subjectAttribute, String spCertificate) implements LoginConnectionRuntimeConfig {
    public SamlConnectionConfiguration {
        idpCertificates = List.copyOf(idpCertificates);
        Objects.requireNonNull(spCertificate);
    }

    public SamlConnectionConfiguration withSpCertificate(String certificate) {
        return new SamlConnectionConfiguration(issuer, ssoUrl, idpCertificates, subjectAttribute, certificate);
    }

    public SamlConnectionConfiguration withIdpCertificates(List<String> certificates) {
        return new SamlConnectionConfiguration(issuer, ssoUrl, certificates, subjectAttribute, spCertificate);
    }
}
