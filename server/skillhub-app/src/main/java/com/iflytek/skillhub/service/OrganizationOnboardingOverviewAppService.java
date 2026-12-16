package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_DIRECTORY_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_DOMAINS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_NAMESPACE_ENTITLEMENTS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.ROTATE_DIRECTORY_SECRETS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.ROTATE_LOGIN_SECRETS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_DIRECTORY_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_LOGIN_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_ORGANIZATION;

import com.iflytek.skillhub.auth.connection.cas.CasAccessProperties;
import com.iflytek.skillhub.auth.connection.saml.SamlAccessProperties;
import com.iflytek.skillhub.auth.connection.ldap.LdapAccessProperties;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.connection.workplace.Workplace;
import com.iflytek.skillhub.auth.connection.oidc.EnterpriseOidcProperties;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreActivation;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.config.DirectoryProvisioningProperties;
import com.iflytek.skillhub.config.DirectoryPullProperties;
import com.iflytek.skillhub.config.FeishuDirectoryProperties;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationPolicy;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse.ActiveProbeStatus;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse.Connection;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse.Directory;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse.Entitlements;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse.FirstLogin;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse.Login;
import com.iflytek.skillhub.repository.OidcPreauthorizationQueryRepository;
import com.iflytek.skillhub.repository.OrganizationOnboardingOverviewQueryRepository;
import com.iflytek.skillhub.service.directory.FeishuDirectoryReconciliationService;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OrganizationOnboardingOverviewAppService {
    private static final Logger log = LoggerFactory.getLogger(OrganizationOnboardingOverviewAppService.class);

    private final OrganizationAuthorizationService authorization;
    private final OrganizationAuthorizationPolicy policy;
    private final OrganizationOnboardingOverviewQueryRepository overview;
    private final OidcPreauthorizationQueryRepository candidates;
    private final OidcPreauthorizationService preauthorization;
    private final EnterpriseOidcProperties oidc;
    private final LdapAccessProperties ldap;
    private final CasAccessProperties cas;
    private final SamlAccessProperties saml;
    private final OrganizationRepository organizations;
    private final EnterpriseLoginDiscoveryService discovery;
    private final EnterpriseIdentityRolloutProperties rollout;
    private final IdentityCoreActivation core;
    private final DirectoryProvisioningProperties directory;
    private final FeishuDirectoryProperties feishu;
    private final DirectoryPullProperties pull;
    private final Clock clock;
    private final TransactionTemplate sectionRead;

    public OrganizationOnboardingOverviewAppService(
            OrganizationAuthorizationService authorization, OrganizationAuthorizationPolicy policy,
            OrganizationOnboardingOverviewQueryRepository overview, OidcPreauthorizationQueryRepository candidates,
            OidcPreauthorizationService preauthorization, EnterpriseOidcProperties oidc,
            LdapAccessProperties ldap, CasAccessProperties cas, SamlAccessProperties saml,
            OrganizationRepository organizations, EnterpriseLoginDiscoveryService discovery,
            EnterpriseIdentityRolloutProperties rollout, IdentityCoreActivation core,
            DirectoryProvisioningProperties directory, FeishuDirectoryProperties feishu, Clock clock,
            DirectoryPullProperties pull,
            PlatformTransactionManager transactionManager
    ) {
        this.authorization = authorization;
        this.policy = policy;
        this.overview = overview;
        this.candidates = candidates;
        this.preauthorization = preauthorization;
        this.oidc = oidc;
        this.ldap = ldap;
        this.cas = cas;
        this.saml = saml;
        this.organizations = organizations;
        this.discovery = discovery;
        this.rollout = rollout;
        this.core = core;
        this.directory = directory;
        this.feishu = feishu;
        this.pull = pull;
        this.clock = clock;
        this.sectionRead = new TransactionTemplate(transactionManager);
        this.sectionRead.setReadOnly(true);
        this.sectionRead.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public OrganizationOnboardingOverviewResponse get(String organizationId, String actorId,
                                                       Map<Long, NamespaceRole> namespaceRoles,
                                                       Set<String> platformRoles) {
        var roles = authorization.requireAllowed(organizationId, actorId, VIEW_ORGANIZATION);
        boolean loginManager = policy.isAllowed(roles, MANAGE_LOGIN_CONNECTIONS);
        boolean directoryVisible = policy.isAllowed(roles, VIEW_DIRECTORY_CONNECTIONS);
        boolean superAdmin = platformRoles != null && platformRoles.contains("SUPER_ADMIN");
        boolean scimEnabled = directory.allows(organizationId);
        boolean feishuEnabled = feishu.allows(organizationId);
        String feishuAppId = feishu.getAppId();

        Login login = policy.isAllowed(roles, VIEW_LOGIN_CONNECTIONS) ? readSection("login",
                () -> loginOverview(organizationId, loginManager, policy.isAllowed(roles, ROTATE_LOGIN_SECRETS)),
                () -> new Login(true, null, null, null, null, null)) : null;

        Directory sources = directoryVisible ? readSection("directory", () -> new Directory(
                false, scimEnabled, feishuEnabled,
                (scimEnabled || feishuEnabled || pull.getProfiles().values().stream().anyMatch(p -> p.available(organizationId)))
                        && policy.isAllowed(roles, MANAGE_DIRECTORY_CONNECTIONS),
                scimEnabled && policy.isAllowed(roles, ROTATE_DIRECTORY_SECRETS),
                overview.directorySources(organizationId, feishuEnabled, feishuAppId,
                        clock.instant().minus(FeishuDirectoryReconciliationService.PREVIEW_LIFETIME))),
                () -> new Directory(true, null, null, null, null, null)) : null;

        var domains = policy.isAllowed(roles, MANAGE_DOMAINS) ? readSection("domains",
                () -> new OrganizationOnboardingOverviewResponse.Domains(false, overview.enabledDomainCount(organizationId)),
                () -> new OrganizationOnboardingOverviewResponse.Domains(true, null)) : null;

        FirstLogin firstLogin = loginManager ? readSection("firstLogin", () -> {
            boolean registrationEnabled = preauthorization.registrationEnabled(organizationId);
            var counts = candidates.count(organizationId, registrationEnabled);
            return new FirstLogin(false, registrationEnabled, counts.eligible(), counts.pending());
        }, () -> new FirstLogin(true, null, null, null)) : null;

        // The mapping index authorizes list/history at organization scope and checks each target for writes.
        Entitlements entitlements = directoryVisible || superAdmin ? readSection("entitlements", () -> {
            boolean orgCanManage = superAdmin || policy.isAllowed(roles, MANAGE_NAMESPACE_ENTITLEMENTS);
            Set<Long> namespaceAdminIds = orgCanManage && !superAdmin ? namespaceRoles.entrySet().stream()
                    .filter(entry -> entry.getValue() == NamespaceRole.OWNER || entry.getValue() == NamespaceRole.ADMIN)
                    .map(Map.Entry::getKey)
                    .collect(Collectors.toSet()) : Set.of();
            return new Entitlements(false, orgCanManage && overview.hasManageableNamespace(superAdmin, namespaceAdminIds),
                    overview.entitlementMappings(organizationId, namespaceRoles, orgCanManage, superAdmin,
                            scimEnabled && directory.isGroupsEnabled(), feishuEnabled, feishuAppId));
        }, () -> new Entitlements(true, null, null)) : null;
        return new OrganizationOnboardingOverviewResponse(login, domains, sources, firstLogin, entitlements);
    }

    private Login loginOverview(String organizationId, boolean canManage, boolean canRotateSecrets) {
        Optional<Organization> activeOrganization = organizations.findById(organizationId)
                .filter(org -> org.getStatus() == OrganizationStatus.ACTIVE);
        boolean ldapAllowed = activeOrganization.filter(org -> ldap.allowsOrganization(org.getSlug())).isPresent();
        boolean casAllowed = activeOrganization.filter(org -> cas.allowsOrganization(org.getSlug())).isPresent();
        boolean samlAllowed = activeOrganization.filter(org -> saml.allowsOrganization(org.getSlug())).isPresent();
        boolean gatewayAllowed = discovery.allowsGatewayLogin(organizationId);
        boolean available = activeOrganization.isPresent()
                && core.modeFor(Optional.of(organizationId)) == IdentityCoreMode.ACTIVE
                && (rollout.allowsOidcLogin(organizationId) || ldapAllowed || casAllowed || samlAllowed || gatewayAllowed
                    || oidc.isEnabled() && (rollout.allowsWorkplace(Workplace.DINGTALK, organizationId)
                        || rollout.allowsWorkplace(Workplace.WECOM, organizationId)));
        boolean managementEnabled = oidc.isEnabled() || ldapAllowed || casAllowed || samlAllowed || gatewayAllowed;
        var discoverable = activeOrganization.map(discovery::publiclyDiscoverableRevisions).orElseGet(Map::of);
        var connections = overview.loginConnections(organizationId).stream().map(row -> new Connection(
                row.id(), row.displayName(), row.status(), row.activeProbeStatus() == ActiveProbeStatus.SUCCEEDED,
                row.protocol(), row.status() == LoginConnectionStatus.ACTIVE && row.activeRevisionId() != null
                        && row.activeRevisionId().equals(discoverable.get(row.id())),
                row.activeRevisionNumber(), row.activeProbeStatus(), row.activeRevisionLastSuccessfulLoginAt(),
                row.lastSuccessfulLoginAt())).toList();
        String shareableSlug = canManage && connections.stream().anyMatch(Connection::publiclyAvailable)
                ? activeOrganization.orElseThrow().getSlug() : null;
        return new Login(false, available, canManage && managementEnabled,
                canRotateSecrets && (oidc.isEnabled() || ldapAllowed), shareableSlug, connections);
    }

    private <T> T readSection(String name, Supplier<T> projection, Supplier<T> unavailable) {
        try {
            return sectionRead.execute(transaction -> projection.get());
        } catch (DataAccessException | TransactionException failure) {
            log.warn("Organization onboarding overview section {} unavailable ({})", name,
                    failure.getClass().getSimpleName());
            return unavailable.get();
        }
    }
}
