package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.ROTATE_LOGIN_SECRETS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_LOGIN_CONNECTIONS;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevision;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.saml.SamlAccessProperties;
import com.iflytek.skillhub.auth.connection.saml.SamlConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.saml.SamlProtocolClient;
import com.iflytek.skillhub.auth.connection.saml.SamlProtocolClient.CertificateInfo;
import com.iflytek.skillhub.auth.connection.saml.SamlProtocolClient.IdpMetadata;
import com.iflytek.skillhub.auth.connection.saml.SamlProtocolException;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretService;
import com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.LoginConnectionResponse;
import com.iflytek.skillhub.dto.SamlLoginConnection;
import com.iflytek.skillhub.repository.SamlCertificateRevocationRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SamlConnectionManagementService {
    private static final Set<String> MUTABLE_ATTRIBUTES = Set.of("email", "mail", "emailaddress", "username", "name",
            "displayname", "givenname", "surname", "cn", "group", "groups", "role", "roles", "memberof",
            "preferred_username", "userprincipalname", "samaccountname", "0.9.2342.19200300.100.1.3", "2.5.4.3");
    private final EnterpriseConnectionAppService management;
    private final OrganizationAuthorizationService authorization;
    private final LoginConnectionRepository connections;
    private final LoginConnectionRevisionRepository revisions;
    private final LoginConnectionSecretService secrets;
    private final SamlAccessProperties settings;
    private final SamlProtocolClient protocol;
    private final EnterpriseSamlTrust trust;
    private final SamlCertificateRevocationRepository revocations;
    private final Clock clock;

    public SamlConnectionManagementService(EnterpriseConnectionAppService management,
            OrganizationAuthorizationService authorization, LoginConnectionRepository connections,
            LoginConnectionRevisionRepository revisions, LoginConnectionSecretService secrets, SamlAccessProperties settings,
            SamlProtocolClient protocol, EnterpriseSamlTrust trust, SamlCertificateRevocationRepository revocations, Clock clock) {
        this.management = management;
        this.authorization = authorization;
        this.connections = connections;
        this.revisions = revisions;
        this.secrets = secrets;
        this.settings = settings;
        this.protocol = protocol;
        this.trust = trust;
        this.revocations = revocations;
        this.clock = clock;
    }

    @Transactional
    public LoginConnectionResponse create(String org, String actor, SamlLoginConnection.Create input) {
        management.requireMutationAuthority(org, actor, MANAGE_LOGIN_CONNECTIONS);
        management.requireSamlEnabled(org);
        var connection = LoginConnection.createOrganizationSaml(org, input.displayName(), actor, clock.instant());
        settings.spEntityId(connection.getPublicHandle());
        connections.saveAndFlush(connection);
        return stageKey(connection, null, actor);
    }

    @Transactional(readOnly = true)
    public SamlLoginConnection.Preview preview(String org, String id, String actor, SamlLoginConnection.Metadata input) {
        authorization.requireAllowed(org, actor, MANAGE_LOGIN_CONNECTIONS);
        management.requireSamlEnabled(org);
        saml(management.requireOrganizationConnection(org, id));
        var metadata = parse(input.metadataXml());
        var revoked = revocations.revokedPublicKeys(org, id, true);
        return new SamlLoginConnection.Preview(metadata.issuer(), metadata.ssoUrl(),
                metadata.certificates().stream().map(cert -> EnterpriseSamlTrust.summary(cert, revoked)).toList());
    }

    @Transactional
    public LoginConnectionResponse revise(String org, String id, String actor, SamlLoginConnection.Revision input) {
        var connection = editable(org, id, actor, MANAGE_LOGIN_CONNECTIONS);
        var previous = management.requireLatestRevision(id, input.expectedRevisionId());
        var metadata = parse(input.metadataXml());
        var old = previous.getSamlConfiguration();
        String attribute = input.subjectAttribute();
        if (!input.stableSubjectConfirmed() || !validAttribute(attribute)) {
            throw new DomainBadRequestException("error.loginConnection.saml.subject");
        }
        if (old.issuer() != null && (!old.issuer().equals(metadata.issuer()) || !Objects.equals(old.subjectAttribute(), attribute))) {
            throw new DomainConflictException("error.loginConnection.saml.identityDomainChanged");
        }
        // The uploaded metadata can contain only the new signing certificate during rollover.
        Map<String, String> certificates = new LinkedHashMap<>();
        for (String der : old.idpCertificates()) {
            certificates.put(protocol.describeCertificate(der).fingerprint(), der);
        }
        for (CertificateInfo cert : metadata.certificates()) {
            certificates.put(cert.fingerprint(), cert.base64Der());
        }
        var approved = input.approvedFingerprints();
        if (approved == null || approved.isEmpty() || approved.size() > 2 || new LinkedHashSet<>(approved).size() != approved.size()
                || !certificates.keySet().containsAll(approved)) {
            throw EnterpriseSamlTrust.invalidCertificate();
        }
        List<String> selected = approved.stream().map(certificates::get).toList();
        var configuration = new SamlConnectionConfiguration(metadata.issuer(), metadata.ssoUrl(), selected, attribute, old.spCertificate());
        trust.usable(connection, configuration, true);
        if (old.equals(configuration)) {
            return management.response(connection, previous);
        }
        return save(connection, previous, configuration, previous.getSecretBindingVersion(), actor, "SAML_REVISION_CREATED");
    }

    private static boolean validAttribute(String attribute) {
        if (attribute == null) {
            return true;
        }
        if (attribute.isBlank() || !attribute.equals(attribute.strip()) || attribute.length() > 256
                || attribute.codePoints().anyMatch(Character::isISOControl)) {
            return false;
        }
        String local = attribute.substring(1 + Math.max(attribute.lastIndexOf('/'), attribute.lastIndexOf(':')));
        return !local.isBlank() && !MUTABLE_ATTRIBUTES.contains(local.toLowerCase(Locale.ROOT));
    }

    private IdpMetadata parse(String xml) {
        try {
            var metadata = protocol.importMetadata(xml);
            settings.requireApprovedEndpoint(metadata.ssoUrl());
            return metadata;
        } catch (SamlProtocolException invalid) {
            throw new DomainBadRequestException(switch (invalid.reason()) {
                case INVALID_CERTIFICATE -> "error.loginConnection.saml.certificate";
                case INVALID_ENDPOINT -> "error.loginConnection.saml.endpoint";
                default -> "error.loginConnection.saml.metadata";
            });
        }
    }

    @Transactional
    public LoginConnectionResponse rotate(String org, String id, String actor, SamlLoginConnection.Rotate input) {
        var connection = editable(org, id, actor, ROTATE_LOGIN_SECRETS);
        return stageKey(connection, management.requireLatestRevision(id, input.expectedRevisionId()), actor);
    }

    private LoginConnectionResponse stageKey(LoginConnection connection, LoginConnectionRevision previous, String actor) {
        var pair = protocol.generateSigningKey();
        byte[] privateKey = pair.privateKeyPkcs8().getBytes(StandardCharsets.US_ASCII);
        long version;
        try {
            version = secrets.writeSaml(connection.getOrganizationId(), connection.getId(), actor, privateKey, clock.instant());
        } finally {
            Arrays.fill(privateKey, (byte) 0);
        }
        var config = previous == null ? new SamlConnectionConfiguration(null, null, List.of(), null, pair.certificate())
                : previous.getSamlConfiguration().withSpCertificate(pair.certificate());
        return save(connection, previous, config, version, actor, previous == null ? "LOGIN_CONNECTION_CREATED" : "SAML_SIGNING_KEY_STAGED");
    }

    @Transactional
    public LoginConnectionResponse rollback(String org, String id, String actor, SamlLoginConnection.Rollback input) {
        var connection = editable(org, id, actor, MANAGE_LOGIN_CONNECTIONS);
        var latest = management.requireLatestRevision(id, input.expectedRevisionId());
        var source = management.requireRevision(id, input.sourceRevisionId());
        if (source.getRevision() >= latest.getRevision()) {
            throw new DomainConflictException("error.loginConnection.revision.changed");
        }
        var config = trust.usable(connection, source.getSamlConfiguration(), true);
        return save(connection, latest, config, source.getSecretBindingVersion(), actor, "SAML_ROLLBACK_STAGED");
    }

    private LoginConnectionResponse save(LoginConnection connection, LoginConnectionRevision previous,
            SamlConnectionConfiguration configuration, long keyVersion, String actor, String action) {
        var revision = revisions.save(LoginConnectionRevision.createSaml(connection.getId(),
                previous == null ? 1 : previous.getRevision() + 1, configuration, keyVersion, actor, clock.instant()));
        management.recordAudit(connection, actor, action, revision.getId(), previous == null ? null : previous.getId(), revision.getId(), true);
        return management.response(connection, revision);
    }

    @Transactional(readOnly = true)
    public String metadata(String org, String id, String actor) {
        authorization.requireAllowed(org, actor, VIEW_LOGIN_CONNECTIONS);
        var connection = saml(management.requireOrganizationConnection(org, id));
        var latest = management.latestRevision(id);
        var revoked = revocations.revokedPublicKeys(org, id, true);
        Set<String> available = new LinkedHashSet<>();
        if (connection.getActiveRevisionId() != null) {
            available.add(management.requireRevision(id, connection.getActiveRevisionId()).getSamlConfiguration().spCertificate());
        }
        available.add(latest.getSamlConfiguration().spCertificate());
        available.removeIf(der -> !trust.usableCertificate(der, revoked));
        if (available.isEmpty()) {
            throw EnterpriseSamlTrust.invalidCertificate();
        }
        String handle = connection.getPublicHandle();
        return protocol.exportMetadata(settings.spEntityId(handle), settings.acsUrl(handle), List.copyOf(available));
    }

    @Transactional
    public LoginConnectionResponse revoke(String org, String id, String actor, SamlLoginConnection.Revoke input) {
        var connection = saml(management.lockOrganizationConnection(org, id, actor, ROTATE_LOGIN_SECRETS));
        if (!input.confirmed() || input.fingerprint() == null || !input.fingerprint().matches("[0-9A-F]{64}")) {
            throw EnterpriseSamlTrust.invalidCertificate();
        }
        var now = clock.instant();
        String der = revocations.findRetainedCertificate(org, id, input.fingerprint()).orElseThrow(EnterpriseSamlTrust::invalidCertificate);
        String publicKey = protocol.describeCertificate(der).publicKeyFingerprint();
        if (revocations.revoke(org, id, input.fingerprint(), publicKey, actor, now)) {
            connection.revokeSamlTransactions(now);
            management.recordAudit(connection, actor, "SAML_CERTIFICATE_REVOKED", connection.getActiveRevisionId(),
                    input.fingerprint(), "REVOKED", true);
        }
        return management.response(connection, management.latestRevision(id));
    }

    private LoginConnection editable(String org, String id, String actor, OrganizationAdministrativeAction action) {
        var connection = saml(management.lockOrganizationConnection(org, id, actor, action));
        management.requireSamlEnabled(org);
        EnterpriseConnectionAppService.requireEditable(connection);
        return connection;
    }

    private LoginConnection saml(LoginConnection connection) {
        if (!connection.isSaml()) {
            throw new DomainNotFoundException("error.loginConnection.notFound");
        }
        return connection;
    }
}
