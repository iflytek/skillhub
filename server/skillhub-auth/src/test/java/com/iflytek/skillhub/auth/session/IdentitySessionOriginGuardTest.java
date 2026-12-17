package com.iflytek.skillhub.auth.session;

import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.iflytek.skillhub.auth.connection.cas.CasAccessProperties;
import com.iflytek.skillhub.auth.connection.gateway.GatewayAccessProperties;
import com.iflytek.skillhub.auth.connection.ldap.LdapAccessProperties;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnection;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentity;
import com.iflytek.skillhub.auth.federation.association.ExternalIdentityRepository;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.federation.core.IdentityCoreMode;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.auth.connection.saml.SamlAccessProperties;
import jakarta.servlet.http.HttpSession;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class IdentitySessionOriginGuardTest {
    @Test
    void rejectsSessionAfterOrganizationAuthorityChanges() {
        HttpSession session = mock(HttpSession.class);
        when(session.getId()).thenReturn("session-1");
        when(session.getAttribute("enterprise.organizationId")).thenReturn("org-1");
        when(session.getAttribute("enterprise.membershipId")).thenReturn("membership-1");
        when(session.getAttribute("enterprise.connectionId")).thenReturn("connection-1");
        PlatformPrincipal principal = new PlatformPrincipal("user-1", "User", null, null,
                "enterprise-oidc:connection-1", java.util.Set.of("USER"));

        IdentitySessionOriginRepository origins = mock(IdentitySessionOriginRepository.class);
        OrganizationRepository organizations = mock(OrganizationRepository.class);
        OrganizationMembershipRepository memberships = mock(OrganizationMembershipRepository.class);
        LoginConnectionRepository connections = mock(LoginConnectionRepository.class);
        ExternalIdentityRepository externalIdentities = mock(ExternalIdentityRepository.class);
        IdentitySessionOrigin origin = IdentitySessionOrigin.create("origin-1",
                IdentitySessionOriginService.hash("session-1"), "user-1", "org-1", "membership-1",
                "connection-1", null, "external-1", Instant.parse("2026-11-26T00:00:00Z"),
                "oidc.id_token", 1, 1, null);
        when(origins.findBySessionKeyHash(IdentitySessionOriginService.hash("session-1")))
                .thenReturn(Optional.of(origin));
        Organization organization = mock(Organization.class);
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        when(organization.getAuthorityVersion()).thenReturn(2L);
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));

        IdentitySessionOriginGuard guard = new IdentitySessionOriginGuard(origins, organizations, memberships,
                connections, externalIdentities, new LdapAccessProperties(), new CasAccessProperties(), new SamlAccessProperties(),
                new GatewayAccessProperties(),
                ignored -> IdentityCoreMode.LEGACY, new EnterpriseIdentityRolloutProperties());

        assertThat(guard.isAllowed(session, principal)).isFalse();
    }

    @Test
    void leavesPublicSessionTypesUnchanged() {
        IdentitySessionOriginGuard guard = new IdentitySessionOriginGuard(
                mock(IdentitySessionOriginRepository.class), mock(OrganizationRepository.class),
                mock(OrganizationMembershipRepository.class), mock(LoginConnectionRepository.class),
                mock(ExternalIdentityRepository.class), new LdapAccessProperties(), new CasAccessProperties(), new SamlAccessProperties(),
                new GatewayAccessProperties(),
                ignored -> IdentityCoreMode.LEGACY, new EnterpriseIdentityRolloutProperties());
        PlatformPrincipal principal = new PlatformPrincipal("user-1", "User", null, null,
                "github", java.util.Set.of("USER"));

        assertThat(guard.isAllowed(null, principal)).isTrue();
    }

    @Test
    void rejectsSessionAfterMembershipSuspension() {
        Fixture fixture = fixture();
        when(fixture.membership.getStatus()).thenReturn(OrganizationMembershipStatus.SUSPENDED);

        assertThat(fixture.guard.isAllowed(fixture.session, fixture.principal)).isFalse();
    }

    @Test
    void rejectsSessionAfterConnectionSuspension() {
        Fixture fixture = fixture();
        when(fixture.connection.getStatus()).thenReturn(LoginConnectionStatus.SUSPENDED);

        assertThat(fixture.guard.isAllowed(fixture.session, fixture.principal)).isFalse();
    }

    @Test
    void rejectsSessionAfterExternalIdentityRevocation() {
        Fixture fixture = fixture();
        when(fixture.externalIdentity.isActive()).thenReturn(false);

        assertThat(fixture.guard.isAllowed(fixture.session, fixture.principal)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ldap_entry_uuid", "ad_object_guid", "ldap_authentik_uid"})
    void ldapSessionNeedsItsOwnOriginAndCurrentOrganizationRollout(String subjectType) {
        var fixture = fixture("ldap");
        when(fixture.externalIdentity().getSubjectType()).thenReturn(subjectType);
        assertThat(fixture.guard().isAllowed(fixture.session(), fixture.principal())).isTrue();
        assertThat(fixture.guard().isAllowed(null, fixture.principal())).isFalse();
        var wrongConnection = new PlatformPrincipal("user-1", "User", null, null,
                "enterprise-ldap:other-connection", Set.of("USER"));
        assertThat(fixture.guard().isAllowed(fixture.session(), wrongConnection)).isFalse();
        var oidcOrigin = fixture();
        assertThat(oidcOrigin.guard().isAllowed(oidcOrigin.session(), fixture.principal())).isFalse();
        fixture.ldapAccess().setAllowedOrganizations(Set.of("another-org"));
        assertThat(fixture.guard().isAllowed(fixture.session(), fixture.principal())).isFalse();
    }

    @Test
    void ldapRejectsUnknownSubjectsAndRevokedAuthentikBindings() {
        var fixture = fixture("ldap");
        var identity = fixture.externalIdentity();
        when(identity.getSubjectType()).thenReturn("ldap_unknown");
        assertThat(fixture.guard().isAllowed(fixture.session(), fixture.principal())).isFalse();
        when(identity.getSubjectType()).thenReturn("ldap_authentik_uid");
        assertThat(fixture.guard().isAllowed(fixture.session(), fixture.principal())).isTrue();
        when(identity.isActive()).thenReturn(false);
        assertThat(fixture.guard().isAllowed(fixture.session(), fixture.principal())).isFalse();
    }

    @Test
    void casOriginIsRevokedEvenWhenConnectionResumesBeforeNextRequest() {
        var fixture = fixture("cas");
        assertThat(fixture.guard().isAllowed(fixture.session(), fixture.principal())).isTrue();

        Instant revokedAt = Instant.parse("2026-11-25T23:59:00Z");
        when(fixture.connection().getCasRevokedAt()).thenReturn(revokedAt);

        assertThat(fixture.guard().isAllowed(fixture.session(), fixture.principal())).isFalse();

        var renewed = fixture("cas", revokedAt);
        when(renewed.connection().getCasRevokedAt()).thenReturn(revokedAt);
        assertThat(renewed.guard().isAllowed(renewed.session(), renewed.principal())).isTrue();
    }

    @Test
    void casAccessRequiresCasBindingAndCurrentOrganizationRollout() {
        var fixture = fixture("cas");
        assertThat(fixture.guard().isAllowed(fixture.session(), fixture.principal())).isTrue();
        assertThat(fixture.guard().isAllowed(null, fixture.principal())).isFalse();

        when(fixture.externalIdentity().getSubjectType()).thenReturn("oidc");
        assertThat(fixture.guard().isAllowed(fixture.session(), fixture.principal())).isFalse();

        when(fixture.externalIdentity().getSubjectType()).thenReturn("cas");
        fixture.casAccess().setAllowedOrganizations(Set.of("another-org"));
        assertThat(fixture.guard().isAllowed(fixture.session(), fixture.principal())).isFalse();
    }

    @Test
    void dingtalkPauseInvalidatesOldSessionAfterResumeAndActiveRevisionMismatchIsRejected() {
        var old = fixture("dingtalk");
        assertThat(old.guard().isAllowed(old.session(), old.principal())).isTrue();
        Instant pausedAt = Instant.parse("2026-11-25T23:59:00Z");
        when(old.connection().getDingtalkRevokedAt()).thenReturn(pausedAt);
        assertThat(old.guard().isAllowed(old.session(), old.principal())).isFalse();

        var renewed = fixture("dingtalk", pausedAt);
        when(renewed.connection().getDingtalkRevokedAt()).thenReturn(pausedAt);
        assertThat(renewed.guard().isAllowed(renewed.session(), renewed.principal())).isTrue();
        when(renewed.connection().getActiveRevisionId()).thenReturn("revision-other");
        assertThat(renewed.guard().isAllowed(renewed.session(), renewed.principal())).isFalse();
    }

    @Test
    void samlPauseInvalidatesOldSessionAfterResumeAndMemberSuspensionBlocksRenewedSession() {
        var old = fixture("saml");
        assertThat(old.guard().isAllowed(old.session(), old.principal())).isTrue();
        Instant pausedAt = Instant.parse("2026-11-25T23:59:00Z");
        when(old.connection().getSamlRevokedAt()).thenReturn(pausedAt);
        assertThat(old.guard().isAllowed(old.session(), old.principal())).isFalse();
        var renewed = fixture("saml", pausedAt);
        when(renewed.connection().getSamlRevokedAt()).thenReturn(pausedAt);
        assertThat(renewed.guard().isAllowed(renewed.session(), renewed.principal())).isTrue();
        when(renewed.membership().getStatus()).thenReturn(OrganizationMembershipStatus.SUSPENDED);
        assertThat(renewed.guard().isAllowed(renewed.session(), renewed.principal())).isFalse();
    }

    @Test
    void gatewaySessionsRequireTheOriginalRevisionAndNeverReviveAfterSuspension() {
        var old = fixture("gateway");
        assertThat(old.guard().isAllowed(old.session(), old.principal())).isTrue();
        when(old.connection().getActiveRevisionId()).thenReturn("revision-2");
        assertThat(old.guard().isAllowed(old.session(), old.principal())).isFalse();
        when(old.connection().getActiveRevisionId()).thenReturn("revision-1");
        when(old.connection().getGatewayRevokedAt()).thenReturn(Instant.parse("2026-11-26T00:01:00Z"));
        assertThat(old.guard().isAllowed(old.session(), old.principal())).isFalse();
    }

    private static Fixture fixture() {
        return fixture("oidc");
    }

    private static Fixture fixture(String protocol) {
        return fixture(protocol, null);
    }

    private static Fixture fixture(String protocol, Instant connectionRevokedAt) {
        HttpSession session = mock(HttpSession.class);
        String originKey = "saml".equals(protocol) ? "server-side-origin" : "session-1";
        when(session.getAttribute(IdentitySessionOriginService.SAML_ORIGIN_KEY_ATTRIBUTE)).thenReturn(originKey);
        when(session.getAttribute(IdentitySessionOriginService.GATEWAY_ORIGIN_KEY_ATTRIBUTE)).thenReturn(originKey);
        when(session.getId()).thenReturn("session-1");
        when(session.getAttribute("enterprise.organizationId")).thenReturn("org-1");
        when(session.getAttribute("enterprise.membershipId")).thenReturn("membership-1");
        when(session.getAttribute("enterprise.connectionId")).thenReturn("connection-1");
        PlatformPrincipal principal = new PlatformPrincipal("user-1", "User", null, null,
                "enterprise-" + protocol + ":connection-1", Set.of("USER"));

        IdentitySessionOriginRepository origins = mock(IdentitySessionOriginRepository.class);
        OrganizationRepository organizations = mock(OrganizationRepository.class);
        OrganizationMembershipRepository memberships = mock(OrganizationMembershipRepository.class);
        LoginConnectionRepository connections = mock(LoginConnectionRepository.class);
        ExternalIdentityRepository externalIdentities = mock(ExternalIdentityRepository.class);
        IdentitySessionOrigin origin = IdentitySessionOrigin.create("origin-1",
                IdentitySessionOriginService.hash(originKey), "user-1", "org-1", "membership-1",
                "connection-1", "revision-1", "external-1", Instant.parse("2026-11-26T00:00:00Z"),
                switch (protocol) {
                    case "ldap" -> IdentitySessionOriginService.LDAP_ASSURANCE;
                    case "saml" -> IdentitySessionOriginService.SAML_ASSURANCE;
                    case "gateway" -> IdentitySessionOriginService.GATEWAY_ASSURANCE;
                    case "cas" -> IdentitySessionOriginService.CAS_ASSURANCE;
                    case "dingtalk" -> IdentitySessionOriginService.DINGTALK_ASSURANCE;
                    default -> "oidc.id_token";
                }, 1, 1, connectionRevokedAt);
        when(origins.findBySessionKeyHash(IdentitySessionOriginService.hash(originKey)))
                .thenReturn(Optional.of(origin));

        Organization organization = mock(Organization.class);
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        when(organization.getAuthorityVersion()).thenReturn(1L);
        when(organization.getSlug()).thenReturn("acme");
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));

        OrganizationMembership membership = mock(OrganizationMembership.class);
        when(membership.getUserId()).thenReturn("user-1");
        when(membership.getStatus()).thenReturn(OrganizationMembershipStatus.ACTIVE);
        when(membership.getAuthorityVersion()).thenReturn(1L);
        when(memberships.findByOrganizationIdAndId("org-1", "membership-1"))
                .thenReturn(Optional.of(membership));

        LoginConnection connection = mock(LoginConnection.class);
        when(connection.getStatus()).thenReturn(LoginConnectionStatus.ACTIVE);
        when(connections.findByOrganizationIdAndId("org-1", "connection-1"))
                .thenReturn(Optional.of(connection));

        ExternalIdentity externalIdentity = mock(ExternalIdentity.class);
        when(externalIdentity.isActive()).thenReturn(true);
        if (!"oidc".equals(protocol)) {
            when(connection.getActiveRevisionId()).thenReturn("revision-1");
            when(connection.isSaml()).thenReturn("saml".equals(protocol));
            when(connection.isGateway()).thenReturn("gateway".equals(protocol));
            when(connection.isDingtalk()).thenReturn("dingtalk".equals(protocol));
            when(connection.getAdapterKey()).thenReturn(protocol);
            when(externalIdentity.getUserId()).thenReturn("user-1");
            when(externalIdentity.getConnectionId()).thenReturn("connection-1");
            when(externalIdentity.getSubjectType()).thenReturn(protocol);
        }
        when(externalIdentities.findByOrganizationIdAndId("org-1", "external-1"))
                .thenReturn(Optional.of(externalIdentity));

        LdapAccessProperties ldapAccess = new LdapAccessProperties();
        ldapAccess.setEnabled("ldap".equals(protocol));
        ldapAccess.setAllowedOrganizations(Set.of("acme"));
        CasAccessProperties casAccess = new CasAccessProperties();
        casAccess.setEnabled("cas".equals(protocol));
        casAccess.setAllowedOrganizations(Set.of("acme"));
        SamlAccessProperties samlAccess = mock(SamlAccessProperties.class);
        when(samlAccess.allowsOrganization("acme")).thenReturn("saml".equals(protocol));
        GatewayAccessProperties gateway = new GatewayAccessProperties();
        gateway.setEnabled("gateway".equals(protocol));
        gateway.setAllowedOrganizations(Set.of("acme"));
        EnterpriseIdentityRolloutProperties rollout = new EnterpriseIdentityRolloutProperties();
        rollout.setOidcLoginEnabled("dingtalk".equals(protocol));
        rollout.setOrganizationAllowlist("dingtalk".equals(protocol) ? Set.of("org-1") : Set.of());
        IdentitySessionOriginGuard guard = new IdentitySessionOriginGuard(origins, organizations, memberships,
                connections, externalIdentities, ldapAccess, casAccess, samlAccess, gateway, ignored -> IdentityCoreMode.ACTIVE,
                rollout);
        return new Fixture(session, principal, membership, connection, externalIdentity, guard, ldapAccess, casAccess);
    }

    private record Fixture(
            HttpSession session,
            PlatformPrincipal principal,
            OrganizationMembership membership,
            LoginConnection connection,
            ExternalIdentity externalIdentity,
            IdentitySessionOriginGuard guard,
            LdapAccessProperties ldapAccess,
            CasAccessProperties casAccess
    ) {}
}
