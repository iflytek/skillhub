package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.policy.OrganizationLoginPolicy;
import com.iflytek.skillhub.auth.policy.OrganizationLoginPolicyRepository;
import com.iflytek.skillhub.auth.policy.OrganizationLoginPolicyState;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationDomainLookupService;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.AuthMethodResponse;
import com.iflytek.skillhub.dto.EnterpriseLoginDiscoveryResponse;
import com.iflytek.skillhub.dto.EnterpriseLoginDiscoveryResponse.LoginOption;
import com.iflytek.skillhub.dto.EnterpriseLoginDiscoveryResponse.OrganizationLoginOptions;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

@Service
public class EnterpriseLoginDiscoveryService {
    private static final Pattern SLUG = Pattern.compile("[a-z0-9](?:[a-z0-9]|-(?=[a-z0-9])){1,63}");
    private final OrganizationRepository organizations;
    private final OrganizationDomainLookupService domains;
    private final LoginConnectionRepository connections;
    private final OrganizationLoginPolicyRepository loginPolicies;
    private final AuthMethodCatalog publicMethods;
    private final EnterpriseIdentityRolloutProperties rollout;
    private final IdentityCoreActivation core;
    private final EnterpriseLdapConnectionService ldapConnections;
    private final EnterpriseCasConnectionService casConnections;
    private final EnterpriseGatewayConnectionService gateway;
    private final EnterpriseSamlConnectionService samlConnections;
    private final WorkplaceConnections workplaces;
    private final EnterpriseDingTalkConnectionService dingtalkConnections;

    public EnterpriseLoginDiscoveryService(
            OrganizationRepository organizations,
            OrganizationDomainLookupService domains,
            LoginConnectionRepository connections,
            OrganizationLoginPolicyRepository loginPolicies,
            AuthMethodCatalog publicMethods,
            EnterpriseIdentityRolloutProperties rollout,
            IdentityCoreActivation core,
            EnterpriseLdapConnectionService ldapConnections,
            EnterpriseCasConnectionService casConnections,
            EnterpriseGatewayConnectionService gateway,
            EnterpriseSamlConnectionService samlConnections,
            WorkplaceConnections workplaces,
            EnterpriseDingTalkConnectionService dingtalkConnections
    ) {
        this.organizations = organizations;
        this.domains = domains;
        this.connections = connections;
        this.loginPolicies = loginPolicies;
        this.publicMethods = publicMethods;
        this.rollout = rollout;
        this.core = core;
        this.ldapConnections = ldapConnections;
        this.casConnections = casConnections;
        this.samlConnections = samlConnections;
        this.workplaces = workplaces;
        this.gateway = gateway;
        this.dingtalkConnections = dingtalkConnections;
    }

    public EnterpriseLoginDiscoveryResponse discover(String identifier, String emailDomain, String returnTo) {
        List<AuthMethodResponse> fallback = publicMethods.listMethods(returnTo).stream()
                .filter(method -> !"ENTERPRISE_REDIRECT".equals(method.methodType()))
                .toList();
        Optional<Organization> organization = (emailDomain != null
                ? domains.findDiscoverableOrganization(emailDomain) : resolve(identifier))
                .filter(item -> item.getStatus() == OrganizationStatus.ACTIVE);
        if (organization.isEmpty()) {
            return new EnterpriseLoginDiscoveryResponse(fallback, List.of());
        }
        Organization item = organization.orElseThrow();
        List<LoginOption> options = activeConnections(item.getId()).stream()
                .flatMap(connection -> loginOption(item.getId(), connection, returnTo).stream())
                .toList();
        if (options.isEmpty()) {
            return new EnterpriseLoginDiscoveryResponse(fallback, List.of());
        }
        String policyState = loginPolicies.findById(item.getId())
                .map(OrganizationLoginPolicy::getState)
                .orElse(OrganizationLoginPolicyState.OPTIONAL)
                .name();
        return new EnterpriseLoginDiscoveryResponse(
                fallback,
                List.of(new OrganizationLoginOptions(item.getSlug(), item.getDisplayName(), options, policyState))
        );
    }

    Map<String, String> publiclyDiscoverableRevisions(Organization organization) {
        if (organization.getStatus() != OrganizationStatus.ACTIVE) {
            return Map.of();
        }
        return activeConnections(organization.getId()).stream()
                .filter(connection -> loginOption(organization.getId(), connection, null).isPresent())
                .collect(Collectors.toMap(LoginConnection::getId, LoginConnection::getActiveRevisionId));
    }

    private List<LoginConnection> activeConnections(String organizationId) {
        return connections.findByOrganizationIdAndStatusOrderByDisplayNameAsc(organizationId, LoginConnectionStatus.ACTIVE);
    }

    boolean allowsGatewayLogin(String organizationId) {
        return gateway.allowsOrganization(organizationId);
    }

    boolean allowsOidcLogin(String organizationId) {
        return rollout.allowsOidcLogin(organizationId)
                && core.modeFor(Optional.of(organizationId)) == IdentityCoreMode.ACTIVE;
    }

    private Optional<LoginOption> loginOption(String organizationId, LoginConnection connection, String returnTo) {
        if (connection.getActiveRevisionId() == null) {
            return Optional.empty();
        }
        if (LoginConnection.OIDC_ADAPTER_KEY.equals(connection.getAdapterKey()) && allowsOidcLogin(organizationId)) {
            return Optional.of(new LoginOption(connection.getDisplayName(),
                    startUrl(connection.getPublicHandle(), returnTo), LoginOption.Protocol.OIDC));
        }
        if (LoginConnection.LDAP_ADAPTER_KEY.equals(connection.getAdapterKey())) {
            try {
                var active = ldapConnections.requireActive(organizationId, connection.getId());
                return Optional.of(new LoginOption(active.displayName(),
                        "/api/v1/auth/enterprise/ldap/" + active.publicHandle() + "/login", LoginOption.Protocol.LDAP));
            } catch (DomainNotFoundException unavailable) {
                return Optional.empty();
            }
        }
        if (connection.isGateway()) {
            try {
                var active = gateway.requireActive(organizationId, connection.getId());
                return Optional.of(new LoginOption(active.displayName(),
                        startUrl("gateway/" + active.publicHandle(), "/".equals(returnTo) ? null : returnTo),
                        LoginOption.Protocol.GATEWAY));
            } catch (DomainNotFoundException unavailable) {
                return Optional.empty();
            }
        }
        if (LoginConnection.SAML_ADAPTER_KEY.equals(connection.getAdapterKey())) {
            try {
                var active = samlConnections.requireActive(organizationId, connection.getId());
                return Optional.of(new LoginOption(active.displayName(),
                        startUrl("saml/" + active.publicHandle(), "/".equals(returnTo) ? null : returnTo),
                        LoginOption.Protocol.SAML));
            } catch (DomainNotFoundException unavailable) {
                return Optional.empty();
            }
        }
        var workplace = connection.workplace();
        if (workplace != null) {
            try {
                workplaces.requireActive(connection, connection.getActiveRevisionId(), connection.getWorkplaceRevokedAt());
            } catch (DomainNotFoundException | DomainConflictException unavailable) {
                return Optional.empty();
            }
            return Optional.of(new LoginOption(connection.getDisplayName(), startUrl(connection.getPublicHandle(), returnTo),
                    LoginOption.Protocol.valueOf(workplace.name())));
        }
        if (LoginConnection.FEISHU_ADAPTER_KEY.equals(connection.getAdapterKey()) && allowsOidcLogin(organizationId)) {
            return Optional.of(new LoginOption(connection.getDisplayName(),
                    startUrl(connection.getPublicHandle(), returnTo), LoginOption.Protocol.FEISHU));
        }
        if (LoginConnection.DINGTALK_ADAPTER_KEY.equals(connection.getAdapterKey()) && allowsOidcLogin(organizationId)) {
            try {
                var active = dingtalkConnections.requireActive(organizationId, connection.getId());
                return Optional.of(new LoginOption(active.displayName(),
                        startUrl(active.publicHandle(), returnTo), LoginOption.Protocol.DINGTALK));
            } catch (DomainNotFoundException unavailable) {
                return Optional.empty();
            }
        }
        if (LoginConnection.CAS_ADAPTER_KEY.equals(connection.getAdapterKey())) {
            try {
                var active = casConnections.requireActive(organizationId, connection.getId());
                return Optional.of(new LoginOption(active.displayName(),
                        startUrl("cas/" + active.publicHandle(), "/".equals(returnTo) ? null : returnTo),
                        LoginOption.Protocol.CAS));
            } catch (DomainNotFoundException unavailable) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private Optional<Organization> resolve(String rawIdentifier) {
        if (rawIdentifier == null) return Optional.empty();
        String identifier = rawIdentifier.trim().toLowerCase(Locale.ROOT);
        if (!SLUG.matcher(identifier).matches()) return Optional.empty();
        return organizations.findBySlug(identifier);
    }

    private static String startUrl(String handle, String returnTo) {
        String url = "/api/v1/auth/enterprise/" + handle + "/start";
        String safeReturnTo = EnterpriseLoginReturnTarget.sanitize(returnTo, "");
        if (safeReturnTo != null) {
            url += "?returnTo=" + URLEncoder.encode(safeReturnTo, StandardCharsets.UTF_8);
        }
        return url;
    }
}
