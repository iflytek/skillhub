package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.auth.policy.OrganizationLoginPolicy;
import com.iflytek.skillhub.auth.policy.OrganizationLoginPolicyRepository;
import com.iflytek.skillhub.auth.policy.OrganizationLoginPolicyState;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationPolicy;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationRole;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.dto.OrganizationLoginPolicyResponse;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse.ActiveProbeStatus;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse.LoginProtocol;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.OrganizationLoginPolicyQueryRepository;
import com.iflytek.skillhub.repository.OrganizationOnboardingOverviewQueryRepository;
import com.iflytek.skillhub.repository.OrganizationOnboardingOverviewQueryRepository.LoginConnectionEvidence;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OrganizationLoginPolicyAppServiceTest {
    private final OrganizationAuthorizationService authorization = mock(OrganizationAuthorizationService.class);
    private final OrganizationAuthorizationPolicy policyMatrix = mock(OrganizationAuthorizationPolicy.class);
    private final OrganizationRepository organizations = mock(OrganizationRepository.class);
    private final OrganizationLoginPolicyRepository policies = mock(OrganizationLoginPolicyRepository.class);
    private final OrganizationOnboardingOverviewQueryRepository overview = mock(OrganizationOnboardingOverviewQueryRepository.class);
    private final OrganizationLoginPolicyQueryRepository queries = mock(OrganizationLoginPolicyQueryRepository.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final Instant now = Instant.parse("2026-12-21T10:00:00Z");
    private final OrganizationLoginPolicyAppService service;

    OrganizationLoginPolicyAppServiceTest() {
        service = new OrganizationLoginPolicyAppService(
                authorization, policyMatrix, organizations, policies, overview, queries, audit,
                new RequestIdAccessor(), new ObjectMapper(), Clock.fixed(now, ZoneOffset.UTC));
    }

    @BeforeEach
    void setUp() {
        Organization organization = mock(Organization.class);
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(authorization.requireAllowed(eq("org-1"), anyString(), any()))
                .thenReturn(Set.of(OrganizationRole.ORG_OWNER));
        when(policyMatrix.isAllowed(any(), any())).thenReturn(true);
        when(queries.activeMemberCount("org-1")).thenReturn(8L);
        when(queries.unboundMemberCount("org-1")).thenReturn(3L);
        when(overview.loginConnections("org-1")).thenReturn(List.of(new LoginConnectionEvidence(
                "conn-1", "Acme SSO", LoginConnectionStatus.ACTIVE, LoginProtocol.OIDC,
                "rev-1", 1L, ActiveProbeStatus.SUCCEEDED, now.minusSeconds(60), now.minusSeconds(120))));
        when(policies.saveAndFlush(any(OrganizationLoginPolicy.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void defaultsToOptionalAndReportsImpactWithoutChangingPolicy() {
        when(policies.findById("org-1")).thenReturn(Optional.empty());

        OrganizationLoginPolicyResponse response = service.get("org-1", "owner", null, null);

        assertThat(response.state()).isEqualTo("OPTIONAL");
        assertThat(response.required()).isFalse();
        assertThat(response.eligible()).isTrue();
        assertThat(response.enterpriseSessionVerified()).isFalse();
        assertThat(response.activeMemberCount()).isEqualTo(8L);
        assertThat(response.unboundMemberCount()).isEqualTo(3L);
        assertThat(response.connections()).singleElement().extracting(c -> c.id()).isEqualTo("conn-1");
    }

    @Test
    void enableRequiresEnterpriseSessionForTheOrganization() {
        when(policies.lockByOrganizationId("org-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.enable("org-1", "owner", 0L, null, "local"))
                .isInstanceOf(DomainForbiddenException.class);
        assertThatThrownBy(() -> service.enable("org-1", "owner", 0L, "org-2", "enterprise-oidc:conn"))
                .isInstanceOf(DomainForbiddenException.class);
    }

    @Test
    void enableRequiresEligibleConnectionAndMatchingVersion() {
        when(overview.loginConnections("org-1")).thenReturn(List.of(new LoginConnectionEvidence(
                "conn-1", "Acme SSO", LoginConnectionStatus.ACTIVE, LoginProtocol.OIDC,
                "rev-1", 1L, ActiveProbeStatus.SUCCEEDED, null, null)));
        when(policies.lockByOrganizationId("org-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.enable("org-1", "owner", 0L, "org-1", "enterprise-oidc:conn"))
                .isInstanceOf(DomainConflictException.class)
                .hasMessageContaining("notEligible");
    }

    @Test
    void enablePersistsRequiredPolicyAndAudits() {
        when(policies.lockByOrganizationId("org-1")).thenReturn(Optional.empty());

        OrganizationLoginPolicyResponse response = service.enable(
                "org-1", "owner", 0L, "org-1", "enterprise-oidc:conn-1");

        assertThat(response.state()).isEqualTo("REQUIRED");
        assertThat(response.required()).isTrue();
        verify(audit).recordOrganizationAdministration(eq("owner"),
                eq("ORGANIZATION_LOGIN_POLICY_ENABLED"), eq("org-1"), eq("LOGIN_POLICY"), any(), anyString());
    }

    @Test
    void rejectsStaleVersionOnEnableAndDisable() {
        OrganizationLoginPolicy existing = OrganizationLoginPolicy.required("org-1", "owner", now.minusSeconds(60));
        when(policies.lockByOrganizationId("org-1")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.enable("org-1", "owner", 99L, "org-1", "enterprise-oidc:conn-1"))
                .isInstanceOf(DomainConflictException.class)
                .hasMessageContaining("versionConflict");
        assertThatThrownBy(() -> service.disable("org-1", "owner", 99L, "org-1", "enterprise-oidc:conn-1"))
                .isInstanceOf(DomainConflictException.class)
                .hasMessageContaining("versionConflict");
    }

    @Test
    void disableMovesRequiredPolicyBackToOptional() {
        OrganizationLoginPolicy policy = OrganizationLoginPolicy.required("org-1", "owner", now.minusSeconds(60));
        when(policies.lockByOrganizationId("org-1")).thenReturn(Optional.of(policy));

        OrganizationLoginPolicyResponse response = service.disable(
                "org-1", "owner", 0L, "org-1", "enterprise-oidc:conn-1");

        assertThat(response.state()).isEqualTo("OPTIONAL");
        verify(audit).recordOrganizationAdministration(eq("owner"),
                eq("ORGANIZATION_LOGIN_POLICY_DISABLED"), eq("org-1"), eq("LOGIN_POLICY"), any(), anyString());
    }

    @Test
    void autoSuspendOnlyChangesRequiredPolicyAndRecordsTrigger() {
        OrganizationLoginPolicy policy = OrganizationLoginPolicy.required("org-1", "owner", now.minusSeconds(60));
        when(policies.lockByOrganizationId("org-1")).thenReturn(Optional.of(policy));

        service.autoSuspendIfRequired("org-1", "conn-1", "rev-2", "CONNECTION_ACTIVATED", "owner");

        assertThat(policy.getState()).isEqualTo(OrganizationLoginPolicyState.SUSPENDED);
        assertThat(policy.getSuspendedReason()).isEqualTo("CONNECTION_ACTIVATED");
        verify(audit).recordOrganizationAdministration(eq("owner"),
                eq("ORGANIZATION_LOGIN_POLICY_AUTO_SUSPENDED"), eq("org-1"), eq("LOGIN_POLICY"), any(), anyString());
    }

    @Test
    void breakGlassCanSuspendAndRestorePolicy() {
        when(policies.lockByOrganizationId("org-1")).thenReturn(Optional.empty());

        OrganizationLoginPolicyResponse suspended = service.breakGlassSuspend("org-1", "admin", "IdP incident");
        assertThat(suspended.state()).isEqualTo("EMERGENCY_SUSPENDED");

        when(policies.lockByOrganizationId("org-1")).thenReturn(Optional.of(
                OrganizationLoginPolicy.emergencySuspended("org-1", "IdP incident", "admin", now)));
        OrganizationLoginPolicyResponse restored = service.breakGlassRestore("org-1", "admin", "resolved");
        assertThat(restored.state()).isEqualTo("OPTIONAL");
    }
}
