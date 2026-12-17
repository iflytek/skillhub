package com.iflytek.skillhub.auth.session;

import com.iflytek.skillhub.auth.connection.workplace.Workplace;
import com.iflytek.skillhub.auth.connection.cas.CasAccessProperties;
import com.iflytek.skillhub.auth.connection.gateway.GatewayAccessProperties;
import com.iflytek.skillhub.auth.connection.ldap.LdapAccessProperties;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryType;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.connection.saml.SamlAccessProperties;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.federation.core.SubjectType;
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
    private final SamlAccessProperties samlAccess;
    private final GatewayAccessProperties gatewayAccess;
    private final CasAccessProperties casAccess;
    private final IdentityCoreActivation activation;
    private final EnterpriseIdentityRolloutProperties rollout;

    public IdentitySessionOriginGuard(IdentitySessionOriginRepository origins,
                                      OrganizationRepository organizations,
                                      OrganizationMembershipRepository memberships,
                                      LoginConnectionRepository connections,
                                      ExternalIdentityRepository externalIdentities,
                                      LdapAccessProperties ldapAccess,
                                      CasAccessProperties casAccess,
                                      SamlAccessProperties samlAccess,
                                      GatewayAccessProperties gatewayAccess,
                                      IdentityCoreActivation activation,
                                      EnterpriseIdentityRolloutProperties rollout) {
        this.origins = origins;
        this.organizations = organizations;
        this.memberships = memberships;
        this.connections = connections;
        this.externalIdentities = externalIdentities;
        this.ldapAccess = ldapAccess;
        this.samlAccess = samlAccess;
        this.gatewayAccess = gatewayAccess;
        this.casAccess = casAccess;
        this.activation = activation;
        this.rollout = rollout;
    }

    public boolean isAllowed(HttpSession session, PlatformPrincipal principal) {
        String provider = principal == null ? null : principal.oauthProvider();
        boolean ldap = provider != null && provider.startsWith(IdentitySessionOriginService.LDAP_PROVIDER_PREFIX);
        boolean cas = provider != null && provider.startsWith(IdentitySessionOriginService.CAS_PROVIDER_PREFIX);
        boolean saml = provider != null && provider.startsWith(IdentitySessionOriginService.SAML_PROVIDER_PREFIX);
        boolean gateway = provider != null && provider.startsWith(IdentitySessionOriginService.GATEWAY_PROVIDER_PREFIX);
        boolean feishu = provider != null && provider.startsWith(IdentitySessionOriginService.FEISHU_PROVIDER_PREFIX);
        Workplace workplace = provider != null && provider.startsWith(Workplace.WECOM.providerPrefix())
                ? Workplace.WECOM : null;
        boolean dingtalk = provider != null && provider.startsWith(IdentitySessionOriginService.DINGTALK_PROVIDER_PREFIX);
        if (!ldap && !cas && !saml && !gateway && !feishu && workplace == null && !dingtalk
                && (session == null || provider == null || !provider.startsWith("enterprise-oidc:"))) {
            return true;
        }
        if (session == null) {
            return false;
        }
        String organizationId = text(session.getAttribute("enterprise.organizationId"));
        String membershipId = text(session.getAttribute("enterprise.membershipId"));
        String connectionId = text(session.getAttribute("enterprise.connectionId"));
        if (organizationId == null || membershipId == null || connectionId == null
                || (ldap && !provider.equals(IdentitySessionOriginService.LDAP_PROVIDER_PREFIX + connectionId))
                || (saml && !provider.equals(IdentitySessionOriginService.SAML_PROVIDER_PREFIX + connectionId))
                || (gateway && !provider.equals(IdentitySessionOriginService.GATEWAY_PROVIDER_PREFIX + connectionId))
                || (cas && !provider.equals(IdentitySessionOriginService.CAS_PROVIDER_PREFIX + connectionId))
                || (workplace != null && !provider.equals(workplace.providerPrefix() + connectionId))
                || (feishu && !provider.equals(IdentitySessionOriginService.FEISHU_PROVIDER_PREFIX + connectionId))
                || (dingtalk && !provider.equals(IdentitySessionOriginService.DINGTALK_PROVIDER_PREFIX + connectionId))) {
            return false;
        }
        String originKey = gateway ? text(session.getAttribute(IdentitySessionOriginService.GATEWAY_ORIGIN_KEY_ATTRIBUTE))
                : saml ? text(session.getAttribute(IdentitySessionOriginService.SAML_ORIGIN_KEY_ATTRIBUTE)) : session.getId();
        if (originKey == null) {
            return false;
        }
        var origin = origins.findBySessionKeyHash(IdentitySessionOriginService.hash(originKey)).orElse(null);
        if (origin == null || origin.isRevoked() || !originMatches(origin, principal.userId(), organizationId, membershipId, connectionId)
                || ldap != IdentitySessionOriginService.LDAP_ASSURANCE.equals(origin.getAssurance())
                || saml != IdentitySessionOriginService.SAML_ASSURANCE.equals(origin.getAssurance())
                || gateway != IdentitySessionOriginService.GATEWAY_ASSURANCE.equals(origin.getAssurance())
                || cas != IdentitySessionOriginService.CAS_ASSURANCE.equals(origin.getAssurance())
                || (workplace == Workplace.WECOM) != Workplace.WECOM.assurance().equals(origin.getAssurance())
                || feishu != IdentitySessionOriginService.FEISHU_ASSURANCE.equals(origin.getAssurance())
                || dingtalk != IdentitySessionOriginService.DINGTALK_ASSURANCE.equals(origin.getAssurance())) {
            return false;
        }
        var organization = organizations.findById(organizationId).orElse(null);
        if (organization == null || organization.getStatus() != OrganizationStatus.ACTIVE
                || organization.getAuthorityVersion() != origin.getOrganizationAuthorityVersion()
                || (ldap && !ldapAccess.allowsOrganization(organization.getSlug()))
                || (cas && !casAccess.allowsOrganization(organization.getSlug()))
                || (saml && !samlAccess.allowsOrganization(organization.getSlug()))
                || (gateway && !gatewayAccess.allowsOrganization(organization.getSlug()))
                || (workplace != null && !rollout.allowsWorkplace(workplace, organizationId))
                || ((ldap || cas || saml || gateway || workplace != null)
                    && activation.modeFor(Optional.of(organizationId)) != IdentityCoreMode.ACTIVE)
                || (dingtalk && (!rollout.isOidcLoginEnabled()
                    || !rollout.getOrganizationAllowlist().contains(organizationId)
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
        if (cas && (!LoginConnection.CAS_ADAPTER_KEY.equals(connection.getAdapterKey())
                    || connection.getActiveRevisionId() == null
                    || !Objects.equals(origin.getCasConnectionRevokedAt(), connection.getCasRevokedAt()))) {
            return false;
        }
        if (saml && (!connection.isSaml() || connection.getActiveRevisionId() == null
                || !Objects.equals(origin.getSamlConnectionRevokedAt(), connection.getSamlRevokedAt()))) {
            return false;
        }
        if (gateway && (!connection.isGateway() || connection.getActiveRevisionId() == null
                || !connection.getActiveRevisionId().equals(origin.getLoginConnectionRevisionId())
                || !Objects.equals(origin.getGatewayConnectionRevokedAt(), connection.getGatewayRevokedAt()))) {
            return false;
        }
        if (feishu && (!connection.isFeishu() || connection.getActiveRevisionId() == null)) {
            return false;
        }
        if (workplace != null && (connection.workplace() != workplace || connection.getActiveRevisionId() == null
                || !connection.getActiveRevisionId().equals(origin.getLoginConnectionRevisionId())
                || !Objects.equals(connection.getWorkplaceRevokedAt(), origin.getWorkplaceConnectionRevokedAt()))) {
            return false;
        }
        // DingTalk sessions carry the connection revocation watermark and exact active revision,
        // so pause/resume or activating another revision cannot revive an older session.
        if (dingtalk && (!connection.isDingtalk() || connection.getActiveRevisionId() == null
                || !Objects.equals(connection.getActiveRevisionId(), origin.getLoginConnectionRevisionId())
                || !Objects.equals(origin.getDingtalkConnectionRevokedAt(), connection.getDingtalkRevokedAt()))) {
            return false;
        }
        return externalIdentities.findByOrganizationIdAndId(organizationId, origin.getExternalIdentityId())
                .map(identity -> {
                    if (!identity.isActive()) {
                        return false;
                    }
                    if (workplace != null) {
                        return principal.userId().equals(identity.getUserId())
                                && membershipId.equals(identity.getWorkplaceMembershipId())
                                && connectionId.equals(identity.getConnectionId())
                                && workplace.key().equals(identity.getSubjectType());
                    }
                    if (ldap || cas || saml || gateway || feishu || dingtalk) {
                        return principal.userId().equals(identity.getUserId())
                                && connectionId.equals(identity.getConnectionId())
                                && (saml ? SubjectType.SAML.value().equals(identity.getSubjectType())
                                    : gateway ? SubjectType.GATEWAY.value().equals(identity.getSubjectType())
                                    : cas ? SubjectType.CAS.value().equals(identity.getSubjectType())
                                    : feishu ? SubjectType.FEISHU.value().equals(identity.getSubjectType())
                                    : dingtalk ? SubjectType.DINGTALK.value().equals(identity.getSubjectType())
                                    : LdapDirectoryType.SUBJECT_TYPES.contains(identity.getSubjectType()));
                    }
                    return true;
                })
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
