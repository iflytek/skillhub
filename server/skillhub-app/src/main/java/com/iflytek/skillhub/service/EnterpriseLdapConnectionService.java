package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.ldap.LdapAccessProperties;
import com.iflytek.skillhub.auth.connection.ldap.LdapConnectionConfiguration;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryType;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRevisionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.connection.secret.LoginConnectionSecretReader;
import com.iflytek.skillhub.auth.federation.core.ExternalIdentityCoordinate;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.federation.core.SubjectRef;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import java.net.URI;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Resolves a server-owned LDAP revision and rechecks it under the authority locks before a write. */
@Service
public class EnterpriseLdapConnectionService {
    private final OrganizationRepository organizations;
    private final LoginConnectionRepository connections;
    private final LoginConnectionRevisionRepository revisions;
    private final LoginConnectionSecretReader secrets;
    private final IdentityCoreActivation activation;
    private final LdapAccessProperties settings;

    public EnterpriseLdapConnectionService(OrganizationRepository organizations, LoginConnectionRepository connections,
            LoginConnectionRevisionRepository revisions, LoginConnectionSecretReader secrets,
            IdentityCoreActivation activation, LdapAccessProperties settings) {
        this.organizations = organizations;
        this.connections = connections;
        this.revisions = revisions;
        this.secrets = secrets;
        this.activation = activation;
        this.settings = settings;
    }

    @Transactional(readOnly = true)
    public ActiveConnection requireActive(String publicHandle) {
        var connection = connections.findByPublicHandle(publicHandle)
                .filter(LoginConnection::isLdap).orElseThrow(EnterpriseLdapConnectionService::unavailable);
        return requireActive(connection, organizations.findById(connection.getOrganizationId()));
    }

    @Transactional(readOnly = true, noRollbackFor = DomainNotFoundException.class)
    public ActiveConnection requireActive(String organizationId, String connectionId) {
        var connection = connections.findByOrganizationIdAndId(organizationId, connectionId)
                .orElseThrow(EnterpriseLdapConnectionService::unavailable);
        return requireActive(connection, organizations.findById(organizationId));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockCurrent(ActiveConnection expected) {
        var organization = organizations.findByIdForWrite(expected.organizationId());
        var connection = connections.lockByOrganizationIdAndId(expected.organizationId(), expected.connectionId())
                .orElseThrow(EnterpriseLdapConnectionService::unavailable);
        if (!expected.revisionId().equals(connection.getActiveRevisionId())) {
            throw unavailable();
        }
        if (requireActive(connection, organization).secretVersion() != expected.secretVersion()) {
            throw unavailable();
        }
    }

    public String secret(ActiveConnection connection) {
        try {
            return secrets.readLdap(connection.organizationId(), connection.connectionId(), connection.secretVersion())
                    .orElseThrow(EnterpriseLdapConnectionService::unavailable);
        } catch (IllegalStateException invalid) {
            throw unavailable();
        }
    }

    public ExternalIdentityCoordinate coordinate(ActiveConnection connection, String normalizedSubject) {
        var subjectType = connection.configuration().directoryType() == LdapDirectoryType.OPENLDAP
                ? new SubjectType("ldap_entry_uuid") : new SubjectType("ad_object_guid");
        return new ExternalIdentityCoordinate(Optional.of(connection.organizationId()), connection.connectionId(),
                URI.create("urn:skillhub:ldap:" + connection.configuration().authority()),
                new SubjectRef(subjectType, normalizedSubject));
    }

    private ActiveConnection requireActive(LoginConnection connection, Optional<Organization> organization) {
        if (!connection.isLdap() || connection.getStatus() != LoginConnectionStatus.ACTIVE
                || connection.getActiveRevisionId() == null
                || organization.filter(value -> value.getStatus() == OrganizationStatus.ACTIVE
                        && settings.allowsOrganization(value.getSlug())).isEmpty()
                || activation.modeFor(Optional.of(connection.getOrganizationId())) != IdentityCoreMode.ACTIVE) {
            throw unavailable();
        }
        var revision = revisions.findByConnectionIdAndId(connection.getId(), connection.getActiveRevisionId())
                .filter(value -> value.getLdapConfiguration() != null && value.getSecretBindingVersion() != null)
                .orElseThrow(EnterpriseLdapConnectionService::unavailable);
        try {
            settings.validateApproval(revision.getLdapConfiguration());
        } catch (LdapDirectoryException rejected) {
            throw unavailable();
        }
        return new ActiveConnection(connection.getOrganizationId(), connection.getId(), revision.getId(),
                connection.getPublicHandle(), connection.getDisplayName(), revision.getLdapConfiguration(),
                revision.getSecretBindingVersion());
    }

    private static DomainNotFoundException unavailable() {
        return new DomainNotFoundException("error.auth.enterprise.ldapUnavailable");
    }

    public record ActiveConnection(String organizationId, String connectionId, String revisionId,
                                   String publicHandle, String displayName, LdapConnectionConfiguration configuration,
                                   long secretVersion) {
    }
}
