package com.iflytek.skillhub.auth.session;

import com.iflytek.skillhub.auth.connection.ldap.LdapAccessProperties;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import jakarta.servlet.http.HttpSession;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** Rechecks enterprise session authority before projecting a request to application code. */
@Service
public class IdentitySessionOriginGuard {
    private final IdentitySessionOriginRepository origins;
    private final OrganizationRepository organizations;
    private final OrganizationMembershipRepository memberships;
    private final LoginConnectionRepository connections;
    private final ExternalIdentityRepository externalIdentities;
    private final LdapAccessProperties ldapAccess;
    private final IdentityCoreActivation activation;

    public IdentitySessionOriginGuard(IdentitySessionOriginRepository origins,
                                      OrganizationRepository organizations,
                                      OrganizationMembershipRepository memberships,
                                      LoginConnectionRepository connections,
                                      ExternalIdentityRepository externalIdentities,
                                      LdapAccessProperties ldapAccess,
                                      IdentityCoreActivation activation) {
        this.origins = origins;
        this.organizations = organizations;
        this.memberships = memberships;
        this.connections = connections;
        this.externalIdentities = externalIdentities;
        this.ldapAccess = ldapAccess;
        this.activation = activation;
    }

    public boolean isAllowed(HttpSession session, PlatformPrincipal principal) {
        String provider = principal == null ? null : principal.oauthProvider();
        boolean ldap = provider != null && provider.startsWith(IdentitySessionOriginService.LDAP_PROVIDER_PREFIX);
        if (!ldap && (session == null || provider == null || !provider.startsWith("enterprise-oidc:"))) {
            return true;
        }
        if (session == null) {
            return false;
        }
        String organizationId = text(session.getAttribute("enterprise.organizationId"));
        String membershipId = text(session.getAttribute("enterprise.membershipId"));
        String connectionId = text(session.getAttribute("enterprise.connectionId"));
        if (organizationId == null || membershipId == null || connectionId == null
                || (ldap && !provider.equals(IdentitySessionOriginService.LDAP_PROVIDER_PREFIX + connectionId))) {
            return false;
        }
        var origin = origins.findBySessionKeyHash(IdentitySessionOriginService.hash(session.getId())).orElse(null);
        if (origin == null || !originMatches(origin, principal.userId(), organizationId, membershipId, connectionId)
                || ldap != IdentitySessionOriginService.LDAP_ASSURANCE.equals(origin.getAssurance())) {
            return false;
        }
        var organization = organizations.findById(organizationId).orElse(null);
        if (organization == null || organization.getStatus() != OrganizationStatus.ACTIVE
                || organization.getAuthorityVersion() != origin.getOrganizationAuthorityVersion()
                || (ldap && (!ldapAccess.allowsOrganization(organization.getSlug())
                             || activation.modeFor(Optional.of(organizationId)) != IdentityCoreMode.ACTIVE))) {
            return false;
        }
        var membership = memberships.findByOrganizationIdAndId(organizationId, membershipId).orElse(null);
        if (membership == null || !principal.userId().equals(membership.getUserId())
                || membership.getStatus() != OrganizationMembershipStatus.ACTIVE
                || membership.getAuthorityVersion() != origin.getMembershipAuthorityVersion()) {
            return false;
        }
        var connection = connections.findByOrganizationIdAndId(organizationId, connectionId).orElse(null);
        if (connection == null || connection.getStatus() != LoginConnectionStatus.ACTIVE
                || (ldap && (connection.getActiveRevisionId() == null
                      || !LoginConnection.LDAP_ADAPTER_KEY.equals(connection.getAdapterKey())))) {
            return false;
        }
        return externalIdentities.findByOrganizationIdAndId(organizationId, origin.getExternalIdentityId())
                .map(identity -> identity.isActive() && (!ldap || (principal.userId().equals(identity.getUserId())
                        && connectionId.equals(identity.getConnectionId())
                        && ("ldap_entry_uuid".equals(identity.getSubjectType())
                             || "ad_object_guid".equals(identity.getSubjectType())))))
                .orElse(false);
    }

    private static boolean originMatches(IdentitySessionOrigin origin, String userId,
                                         String organizationId, String membershipId, String connectionId) {
        return Objects.equals(origin.getUserId(), userId)
                && Objects.equals(origin.getOrganizationId(), organizationId)
                && Objects.equals(origin.getMembershipId(), membershipId)
                && Objects.equals(origin.getLoginConnectionId(), connectionId);
    }

    private static String text(Object value) {
        return value instanceof String string && !string.isBlank() ? string : null;
    }
}
