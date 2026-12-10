package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.saml.SamlAccessProperties;
import com.iflytek.skillhub.auth.connection.saml.SamlConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.saml.SamlProtocolClient;
import com.iflytek.skillhub.auth.connection.saml.SamlProtocolClient.CertificateInfo;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.dto.SamlLoginConnection;
import com.iflytek.skillhub.repository.SamlCertificateRevocationRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
class EnterpriseSamlTrust {
    private final SamlProtocolClient protocol;
    private final SamlCertificateRevocationRepository revocations;
    private final SamlAccessProperties settings;
    private final Clock clock;

    EnterpriseSamlTrust(SamlProtocolClient protocol, SamlCertificateRevocationRepository revocations,
                        SamlAccessProperties settings, Clock clock) {
        this.protocol = protocol;
        this.revocations = revocations;
        this.settings = settings;
        this.clock = clock;
    }

    SamlConnectionConfiguration usable(LoginConnection connection, SamlConnectionConfiguration configuration,
                                       boolean requireEveryCertificate) {
        if (configuration == null || configuration.issuer() == null || configuration.idpCertificates().isEmpty()) {
            throw new DomainBadRequestException("error.loginConnection.saml.metadataRequired");
        }
        settings.requireApprovedEndpoint(configuration.ssoUrl());
        settings.spEntityId(connection.getPublicHandle());
        Set<String> revoked = revocations.revokedPublicKeys(connection.getOrganizationId(), connection.getId(), true);
        if (!usableCertificate(configuration.spCertificate(), revoked)) {
            throw invalidCertificate();
        }
        List<String> usable = configuration.idpCertificates().stream().filter(cert -> usableCertificate(cert, revoked)).toList();
        if (usable.isEmpty() || requireEveryCertificate && usable.size() != configuration.idpCertificates().size()) {
            throw invalidCertificate();
        }
        return usable.size() == configuration.idpCertificates().size() ? configuration : configuration.withIdpCertificates(usable);
    }

    Set<String> revoked(String organizationId, String connectionId) {
        return revocations.revokedPublicKeys(organizationId, connectionId, false);
    }

    boolean usableCertificate(String der, Set<String> revoked) {
        CertificateInfo cert = protocol.describeCertificate(der);
        Instant now = clock.instant();
        return !now.isBefore(cert.notBefore()) && now.isBefore(cert.notAfter()) && !revoked.contains(cert.publicKeyFingerprint());
    }

    SamlLoginConnection.Settings describe(SamlConnectionConfiguration configuration, Set<String> revoked) {
        if (configuration == null) {
            return null;
        }
        return new SamlLoginConnection.Settings(configuration.issuer(), configuration.ssoUrl(), configuration.subjectAttribute(),
                configuration.idpCertificates().stream().map(protocol::describeCertificate).map(cert -> summary(cert, revoked)).toList(),
                summary(protocol.describeCertificate(configuration.spCertificate()), revoked));
    }

    static SamlLoginConnection.Certificate summary(CertificateInfo certificate, Set<String> revoked) {
        return new SamlLoginConnection.Certificate(certificate.fingerprint(), certificate.notBefore(), certificate.notAfter(),
                revoked.contains(certificate.publicKeyFingerprint()));
    }

    static DomainBadRequestException invalidCertificate() {
        return new DomainBadRequestException("error.loginConnection.saml.certificate");
    }
}
