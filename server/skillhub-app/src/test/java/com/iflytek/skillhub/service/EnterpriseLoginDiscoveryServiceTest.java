package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.policy.OrganizationLoginPolicyRepository;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationDomainLookupService;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.AuthMethodResponse;
import com.iflytek.skillhub.dto.EnterpriseLoginDiscoveryResponse;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class EnterpriseLoginDiscoveryServiceTest {
    private final OrganizationDomainLookupService domains = mock(OrganizationDomainLookupService.class);

    @Test
    void onlyReturnsOpaqueHandleForAllowlistedActiveOrganization() {
        OrganizationRepository organizations = mock(OrganizationRepository.class);
        LoginConnectionRepository connections = mock(LoginConnectionRepository.class);
        AuthMethodCatalog methods = mock(AuthMethodCatalog.class);
        EnterpriseIdentityRolloutProperties rollout = new EnterpriseIdentityRolloutProperties();
        rollout.setOidcLoginEnabled(true);
        rollout.setOrganizationAllowlist(java.util.Set.of("org-1"));
        when(methods.listMethods("/dashboard")).thenReturn(List.of(
                new AuthMethodResponse("local", "PASSWORD", "local", "Local", "/local")));
        Organization organization = mock(Organization.class);
        when(organization.getId()).thenReturn("org-1");
        when(organization.getSlug()).thenReturn("acme");
        when(organization.getDisplayName()).thenReturn("Acme");
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        when(organizations.findBySlug("acme")).thenReturn(Optional.of(organization));
        LoginConnection connection = mock(LoginConnection.class);
        when(connection.getDisplayName()).thenReturn("Acme SSO");
        when(connection.getPublicHandle()).thenReturn("opaque-handle");
        when(connection.getAdapterKey()).thenReturn(LoginConnection.OIDC_ADAPTER_KEY);
        when(connection.getActiveRevisionId()).thenReturn("revision-1");
        when(connections.findByOrganizationIdAndStatusOrderByDisplayNameAsc("org-1", LoginConnectionStatus.ACTIVE))
                .thenReturn(List.of(connection));

        EnterpriseLoginDiscoveryResponse response = new EnterpriseLoginDiscoveryService(
                organizations, domains, connections, mock(OrganizationLoginPolicyRepository.class), methods, rollout, id -> IdentityCoreMode.ACTIVE,
                mock(EnterpriseLdapConnectionService.class),
                mock(EnterpriseCasConnectionService.class), mock(EnterpriseGatewayConnectionService.class), mock(EnterpriseSamlConnectionService.class),
                mock(WorkplaceConnections.class), mock(EnterpriseDingTalkConnectionService.class))
                .discover("ACME", null, "/dashboard");

        assertThat(response.publicMethods()).extracting(AuthMethodResponse::methodType)
                .containsExactly("PASSWORD");
        assertThat(response.organizations()).singleElement().satisfies(options -> {
            assertThat(options.slug()).isEqualTo("acme");
            assertThat(options.loginOptions()).singleElement().satisfies(option -> {
                assertThat(option.protocol()).isEqualTo(EnterpriseLoginDiscoveryResponse.LoginOption.Protocol.OIDC);
                assertThat(option.actionUrl()).isEqualTo(
                        "/api/v1/auth/enterprise/opaque-handle/start?returnTo=%2Fdashboard");
            });
        });
        verifyNoInteractions(domains);
    }

    @Test
    void unavailableOrganizationReturnsPublicMethodsWithoutInternalDetails() {
        OrganizationRepository organizations = mock(OrganizationRepository.class);
        LoginConnectionRepository connections = mock(LoginConnectionRepository.class);
        AuthMethodCatalog methods = mock(AuthMethodCatalog.class);
        when(methods.listMethods(null)).thenReturn(List.of(
                new AuthMethodResponse("local", "PASSWORD", "local", "Local", "/local")));
        EnterpriseIdentityRolloutProperties rollout = new EnterpriseIdentityRolloutProperties();
        rollout.setOidcLoginEnabled(true);
        rollout.setOrganizationAllowlist(java.util.Set.of("org-1"));
        when(organizations.findBySlug("unknown")).thenReturn(Optional.empty());

        EnterpriseLoginDiscoveryResponse response = new EnterpriseLoginDiscoveryService(
                organizations, domains, connections, mock(OrganizationLoginPolicyRepository.class), methods, rollout, id -> IdentityCoreMode.ACTIVE,
                mock(EnterpriseLdapConnectionService.class),
                mock(EnterpriseCasConnectionService.class), mock(EnterpriseGatewayConnectionService.class), mock(EnterpriseSamlConnectionService.class),
                mock(WorkplaceConnections.class), mock(EnterpriseDingTalkConnectionService.class))
                .discover("unknown", null, null);

        assertThat(response.organizations()).isEmpty();
        assertThat(response.publicMethods()).hasSize(1);
    }

    @Test
    void discoversEligibleLdapIndependentlyOfOidcAndOmitsUnavailableDirectory() {
        var organizations = mock(OrganizationRepository.class);
        var connections = mock(LoginConnectionRepository.class);
        var methods = mock(AuthMethodCatalog.class);
        var ldap = mock(EnterpriseLdapConnectionService.class);
        var organization = mock(Organization.class);
        when(organization.getId()).thenReturn("org-1");
        when(organization.getSlug()).thenReturn("acme");
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        when(organizations.findBySlug("acme")).thenReturn(Optional.of(organization));
        var available = mock(LoginConnection.class);
        when(available.getId()).thenReturn("ldap-a");
        when(available.getAdapterKey()).thenReturn(LoginConnection.LDAP_ADAPTER_KEY);
        when(available.getActiveRevisionId()).thenReturn("revision-a");
        var unavailable = mock(LoginConnection.class);
        when(unavailable.getId()).thenReturn("ldap-b");
        when(unavailable.getAdapterKey()).thenReturn(LoginConnection.LDAP_ADAPTER_KEY);
        when(unavailable.getActiveRevisionId()).thenReturn("revision-b");
        when(ldap.requireActive("org-1", "ldap-a")).thenReturn(new EnterpriseLdapConnectionService.ActiveConnection(
                "org-1", "ldap-a", "revision-a", "opaque", "Company Directory", null, 1L));
        when(ldap.requireActive("org-1", "ldap-b")).thenThrow(new DomainNotFoundException("ldap unavailable"));
        when(connections.findByOrganizationIdAndStatusOrderByDisplayNameAsc("org-1", LoginConnectionStatus.ACTIVE))
                .thenReturn(List.of(available, unavailable));

        var response = new EnterpriseLoginDiscoveryService(organizations, domains, connections, mock(OrganizationLoginPolicyRepository.class), methods,
                new EnterpriseIdentityRolloutProperties(), id -> IdentityCoreMode.ACTIVE,
                ldap, mock(EnterpriseCasConnectionService.class), mock(EnterpriseGatewayConnectionService.class), mock(EnterpriseSamlConnectionService.class),
                mock(WorkplaceConnections.class), mock(EnterpriseDingTalkConnectionService.class))
                .discover("acme", null, "/dashboard");

        assertThat(response.organizations()).singleElement().satisfies(options ->
                assertThat(options.loginOptions()).containsExactly(new EnterpriseLoginDiscoveryResponse.LoginOption(
                        "Company Directory", "/api/v1/auth/enterprise/ldap/opaque/login",
                        EnterpriseLoginDiscoveryResponse.LoginOption.Protocol.LDAP)));
    }

    @Test
    void discoversOnlyApprovedCasConnectionsWithoutPublishingCasServerDetails() {
        var organizations = mock(OrganizationRepository.class);
        var connections = mock(LoginConnectionRepository.class);
        var methods = mock(AuthMethodCatalog.class);
        var cas = mock(EnterpriseCasConnectionService.class);
        var organization = mock(Organization.class);
        when(organization.getId()).thenReturn("org-1");
        when(organization.getSlug()).thenReturn("acme");
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        when(organizations.findBySlug("acme")).thenReturn(Optional.of(organization));
        when(methods.listMethods("/dashboard?tab=skills")).thenReturn(List.of());
        var approved = mock(LoginConnection.class);
        when(approved.getId()).thenReturn("cas-a");
        when(approved.getActiveRevisionId()).thenReturn("revision-a");
        when(approved.getAdapterKey()).thenReturn(LoginConnection.CAS_ADAPTER_KEY);
        var disabled = mock(LoginConnection.class);
        when(disabled.getId()).thenReturn("cas-b");
        when(disabled.getActiveRevisionId()).thenReturn("revision-b");
        when(disabled.getAdapterKey()).thenReturn(LoginConnection.CAS_ADAPTER_KEY);
        when(connections.findByOrganizationIdAndStatusOrderByDisplayNameAsc("org-1", LoginConnectionStatus.ACTIVE))
                .thenReturn(List.of(approved, disabled));
        when(cas.requireActive("org-1", "cas-a")).thenReturn(new EnterpriseCasConnectionService.ActiveConnection(
                "org-1", "cas-a", "revision-a", "opaque-cas", "Company CAS", null, null));
        when(cas.requireActive("org-1", "cas-b")).thenThrow(new DomainNotFoundException("cas unavailable"));

        var discovery = new EnterpriseLoginDiscoveryService(organizations, domains, connections, mock(OrganizationLoginPolicyRepository.class), methods,
                new EnterpriseIdentityRolloutProperties(), id -> IdentityCoreMode.ACTIVE,
                mock(EnterpriseLdapConnectionService.class), cas, mock(EnterpriseGatewayConnectionService.class), mock(EnterpriseSamlConnectionService.class),
                mock(WorkplaceConnections.class), mock(EnterpriseDingTalkConnectionService.class));
        var response = discovery.discover("acme", null, "/dashboard?tab=skills");

        assertThat(response.organizations()).singleElement().satisfies(options ->
                assertThat(options.loginOptions()).containsExactly(new EnterpriseLoginDiscoveryResponse.LoginOption(
                        "Company CAS", "/api/v1/auth/enterprise/cas/opaque-cas/start?returnTo=%2Fdashboard%3Ftab%3Dskills",
                        EnterpriseLoginDiscoveryResponse.LoginOption.Protocol.CAS)));
    }

    @Test
    void verifiedDomainOffersOnlyAvailableSamlConnectionsAndPreservesPrivateReturn() {
        var organizations = mock(OrganizationRepository.class);
        var connections = mock(LoginConnectionRepository.class);
        var methods = mock(AuthMethodCatalog.class);
        var saml = mock(EnterpriseSamlConnectionService.class);
        var organization = mock(Organization.class);
        when(organization.getId()).thenReturn("org-saml");
        when(organization.getSlug()).thenReturn("acme");
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        when(domains.findDiscoverableOrganization("example.com")).thenReturn(Optional.of(organization));
        var connection = mock(LoginConnection.class);
        when(connection.getId()).thenReturn("staff");
        when(connection.getActiveRevisionId()).thenReturn("revision-1");
        when(connection.getAdapterKey()).thenReturn(LoginConnection.SAML_ADAPTER_KEY);
        when(connections.findByOrganizationIdAndStatusOrderByDisplayNameAsc("org-saml", LoginConnectionStatus.ACTIVE))
                .thenReturn(List.of(connection));
        var active = new EnterpriseSamlConnectionService.ActiveConnection("org-saml", "staff", "revision-1", "staff-saml",
                "Company SSO", null, null, "https://skillhub.example/saml/sp/staff-saml",
                "https://skillhub.example/api/v1/auth/enterprise/saml/staff-saml/acs");
        when(saml.requireActive("org-saml", "staff")).thenReturn(active)
                .thenThrow(new DomainNotFoundException("unavailable"));
        var service = new EnterpriseLoginDiscoveryService(organizations, domains, connections, mock(OrganizationLoginPolicyRepository.class), methods,
                new EnterpriseIdentityRolloutProperties(), id -> IdentityCoreMode.ACTIVE,
                mock(EnterpriseLdapConnectionService.class), mock(EnterpriseCasConnectionService.class), mock(EnterpriseGatewayConnectionService.class), saml,
                mock(WorkplaceConnections.class), mock(EnterpriseDingTalkConnectionService.class));
        String destination = "/space/team/private";
        assertThat(service.discover(null, "example.com", destination).organizations()).singleElement().satisfies(org ->
                assertThat(org.loginOptions()).containsExactly(new EnterpriseLoginDiscoveryResponse.LoginOption(
                        "Company SSO", "/api/v1/auth/enterprise/saml/staff-saml/start?returnTo=%2Fspace%2Fteam%2Fprivate",
                        EnterpriseLoginDiscoveryResponse.LoginOption.Protocol.SAML)));
        assertThat(service.discover(null, "example.com", destination).organizations()).isEmpty();
    }

    @Test
    void emailDiscoveryUsesOnlyPublicDomainOwnershipAndReadsCurrentVisibilityOnEachLookup() {
        var organizations = mock(OrganizationRepository.class);
        var connections = mock(LoginConnectionRepository.class);
        var methods = mock(AuthMethodCatalog.class);
        var rollout = new EnterpriseIdentityRolloutProperties();
        rollout.setOidcLoginEnabled(true);
        rollout.setOrganizationAllowlist(java.util.Set.of("org-1"));
        var service = new EnterpriseLoginDiscoveryService(organizations, domains, connections, mock(OrganizationLoginPolicyRepository.class), methods,
                rollout, id -> IdentityCoreMode.ACTIVE, mock(EnterpriseLdapConnectionService.class),
                mock(EnterpriseCasConnectionService.class), mock(EnterpriseGatewayConnectionService.class), mock(EnterpriseSamlConnectionService.class),
                mock(WorkplaceConnections.class), mock(EnterpriseDingTalkConnectionService.class));
        var org = mock(Organization.class);
        when(org.getId()).thenReturn("org-1");
        when(org.getSlug()).thenReturn("acme");
        when(org.getDisplayName()).thenReturn("Acme");
        when(org.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        when(domains.findDiscoverableOrganization("example.com")).thenReturn(Optional.empty(), Optional.of(org), Optional.empty());
        var oidc = mock(LoginConnection.class);
        when(oidc.getAdapterKey()).thenReturn(LoginConnection.OIDC_ADAPTER_KEY);
        when(oidc.getActiveRevisionId()).thenReturn("revision");
        when(oidc.getPublicHandle()).thenReturn("work");
        when(oidc.getDisplayName()).thenReturn("Staff");
        when(connections.findByOrganizationIdAndStatusOrderByDisplayNameAsc("org-1", LoginConnectionStatus.ACTIVE))
                .thenReturn(List.of(oidc));
        String destination = "/space/team/skill";
        when(methods.listMethods(destination)).thenReturn(List.of(new AuthMethodResponse("local", "PASSWORD", "local", "Local", "/local")));

        var hidden = service.discover(null, "example.com", destination);
        assertThat(hidden.organizations()).isEmpty();
        assertThat(hidden.publicMethods()).extracting(AuthMethodResponse::methodType).containsExactly("PASSWORD");
        assertThat(service.discover(null, "example.com", destination).organizations()).singleElement().satisfies(result -> {
            assertThat(result.slug()).isEqualTo("acme");
            assertThat(result.loginOptions()).containsExactly(new EnterpriseLoginDiscoveryResponse.LoginOption(
                    "Staff", "/api/v1/auth/enterprise/work/start?returnTo=%2Fspace%2Fteam%2Fskill",
                    EnterpriseLoginDiscoveryResponse.LoginOption.Protocol.OIDC));
        });
        assertThat(service.discover(null, "example.com", destination)).isEqualTo(hidden);
        assertThat(service.discover(null, "branch.example.com", destination)).isEqualTo(hidden);
        when(domains.findDiscoverableOrganization("example.com")).thenReturn(Optional.of(org));
        when(connections.findByOrganizationIdAndStatusOrderByDisplayNameAsc("org-1", LoginConnectionStatus.ACTIVE))
                .thenReturn(List.of());
        assertThat(service.discover(null, "example.com", destination)).isEqualTo(hidden);
        when(org.getStatus()).thenReturn(OrganizationStatus.SUSPENDED);
        when(connections.findByOrganizationIdAndStatusOrderByDisplayNameAsc("org-1", LoginConnectionStatus.ACTIVE))
                .thenReturn(List.of(oidc));
        assertThat(service.discover(null, "example.com", destination)).isEqualTo(hidden);
        verifyNoInteractions(organizations);
    }
}
