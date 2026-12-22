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
import com.iflytek.skillhub.auth.policy.OrganizationSetupLink;
import com.iflytek.skillhub.auth.policy.OrganizationSetupLinkRepository;
import com.iflytek.skillhub.auth.policy.OrganizationSetupScope;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationPolicy;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.organization.SetupLinkAuthorizationContext;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.dto.OrganizationLoginPolicyResponse;
import com.iflytek.skillhub.dto.OrganizationSetupLinkCreateRequest;
import com.iflytek.skillhub.dto.OrganizationSetupLinkResponse;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class OrganizationSetupLinkAppServiceTest {
    private final OrganizationSetupLinkRepository links = mock(OrganizationSetupLinkRepository.class);
    private final OrganizationRepository organizations = mock(OrganizationRepository.class);
    private final OrganizationAuthorizationService authorization = mock(OrganizationAuthorizationService.class);
    private final OrganizationOnboardingOverviewAppService overview = mock(OrganizationOnboardingOverviewAppService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final Instant now = Instant.parse("2026-12-21T12:00:00Z");
    private final OrganizationSetupLinkAppService service;

    OrganizationSetupLinkAppServiceTest() {
        service = new OrganizationSetupLinkAppService(links, organizations, authorization,
                new OrganizationAuthorizationPolicy(), overview, audit,
                new RequestIdAccessor(), new ObjectMapper(), Clock.fixed(now, ZoneOffset.UTC));
    }

    @BeforeEach
    void setUp() {
        Organization organization = mock(Organization.class);
        when(organization.getId()).thenReturn("org-1");
        when(organization.getSlug()).thenReturn("acme");
        when(organization.getDisplayName()).thenReturn("Acme");
        when(organization.getStatus()).thenReturn(OrganizationStatus.ACTIVE);
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(links.saveAndFlush(any(OrganizationSetupLink.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(links.save(any(OrganizationSetupLink.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void createHashesTokenAndRevokesPreviousActiveLinkForSameScope() {
        OrganizationSetupLink previous = OrganizationSetupLink.create("old", "org-1",
                "a".repeat(64), "DOMAINS,LOGIN", now.plusSeconds(3600), "owner", now.minusSeconds(60), "old");
        when(links.lockActiveByOrganizationId("org-1")).thenReturn(List.of(previous));

        OrganizationSetupLinkResponse response = service.create("org-1", "owner",
                new OrganizationSetupLinkCreateRequest(List.of("LOGIN", "DOMAINS"), "IT admin", 7));

        assertThat(response.status()).isEqualTo("ACTIVE");
        assertThat(response.scopes()).containsExactly("DOMAINS", "LOGIN");
        assertThat(response.token()).isNotBlank();
        assertThat(previous.getRevokedAt()).isEqualTo(now);
        ArgumentCaptor<OrganizationSetupLink> saved = ArgumentCaptor.forClass(OrganizationSetupLink.class);
        verify(links).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getTokenHash()).isNotEqualTo(response.token());
        assertThat(saved.getValue().getTokenHash()).hasSize(64);
        verify(audit).recordOrganizationAdministration(eq("owner"), eq("ORGANIZATION_SETUP_LINK_CREATED"),
                eq("org-1"), anyString(), any(), anyString());
    }

    @Test
    void createRequiresActorPermissionForEveryGrantedScopeAction() {
        service.create("org-1", "owner",
                new OrganizationSetupLinkCreateRequest(List.of("LOGIN_SECRETS"), "IT admin", 7));

        verify(authorization).requireAllowed("org-1", "owner",
                OrganizationAdministrativeAction.ROTATE_LOGIN_SECRETS);
        verify(authorization).requireAllowed("org-1", "owner",
                OrganizationAdministrativeAction.VIEW_LOGIN_CONNECTIONS);
    }

    @Test
    void reissueRevokesOriginalAndKeepsScopesRecipientAndLifetime() {
        OrganizationSetupLink original = OrganizationSetupLink.create("link-1", "org-1",
                "a".repeat(64), "DOMAINS,LOGIN", now.plusSeconds(5 * 86400), "owner",
                now.minusSeconds(2 * 86400), "IT admin");
        when(links.findByOrganizationIdAndId("org-1", "link-1")).thenReturn(Optional.of(original));

        OrganizationSetupLinkResponse response = service.reissue("org-1", "link-1", "owner");

        assertThat(original.getRevokedAt()).isEqualTo(now);
        assertThat(response.id()).isNotEqualTo("link-1");
        assertThat(response.token()).isNotBlank();
        assertThat(response.scopes()).containsExactly("DOMAINS", "LOGIN");
        assertThat(response.recipientLabel()).isEqualTo("IT admin");
        assertThat(response.expiresAt()).isEqualTo(now.plusSeconds(7 * 86400));
        verify(audit).recordOrganizationAdministration(eq("owner"), eq("ORGANIZATION_SETUP_LINK_REISSUED"),
                eq("org-1"), eq(response.id()), any(), anyString());
    }

    @Test
    void rejectsEmptyOrInvalidScopes() {
        assertThatThrownBy(() -> service.create("org-1", "owner",
                new OrganizationSetupLinkCreateRequest(List.of(), null, 7)))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> service.create("org-1", "owner",
                new OrganizationSetupLinkCreateRequest(List.of("UNKNOWN"), null, 7)))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void redeemRejectsRevokedOrExpiredLink() {
        OrganizationSetupLink revoked = OrganizationSetupLink.create("link-1", "org-1",
                OrganizationSetupLinkAppService.hash("token-1"), "DOMAINS", now.plusSeconds(3600),
                "owner", now.minusSeconds(60), "IT");
        revoked.revoke(now.minusSeconds(10));
        when(links.lockByTokenHash(OrganizationSetupLinkAppService.hash("token-1")))
                .thenReturn(Optional.of(revoked));

        assertThatThrownBy(() -> service.redeem("token-1"))
                .isInstanceOf(DomainForbiddenException.class);
    }

    @Test
    void redeemReturnsScopedSessionAndMarksLinkUsed() {
        OrganizationSetupLink link = OrganizationSetupLink.create("link-1", "org-1",
                OrganizationSetupLinkAppService.hash("token-1"), "DOMAINS,LOGIN", now.plusSeconds(3600),
                "owner", now.minusSeconds(60), "IT");
        when(links.lockByTokenHash(OrganizationSetupLinkAppService.hash("token-1")))
                .thenReturn(Optional.of(link));

        var session = service.redeem("token-1");

        assertThat(session.organizationId()).isEqualTo("org-1");
        assertThat(session.scopes()).containsExactlyInAnyOrder(OrganizationSetupScope.DOMAINS, OrganizationSetupScope.LOGIN);
        assertThat(link.getLastUsedAt()).isEqualTo(now);
        assertThat(link.getRedeemedAt()).isEqualTo(now);
        verify(links).save(link);
        assertThatThrownBy(() -> service.redeem("token-1"))
                .isInstanceOf(DomainForbiddenException.class);
    }

    @Test
    void revokedSessionIsClearedAndRejected() {
        OrganizationSetupLink link = OrganizationSetupLink.create("link-1", "org-1",
                "a".repeat(64), "DOMAINS", now.plusSeconds(3600), "owner", now.minusSeconds(60), "IT");
        link.revoke(now.minusSeconds(1));
        when(links.findByOrganizationIdAndId("org-1", "link-1")).thenReturn(Optional.of(link));
        var httpSession = new org.springframework.mock.web.MockHttpSession();
        httpSession.setAttribute(OrganizationSetupLinkAppService.SESSION_LINK_ID, "link-1");
        httpSession.setAttribute(OrganizationSetupLinkAppService.SESSION_ORGANIZATION_ID, "org-1");

        assertThatThrownBy(() -> service.requireSession(httpSession))
                .isInstanceOf(DomainForbiddenException.class);
        assertThat(httpSession.getAttribute(OrganizationSetupLinkAppService.SESSION_LINK_ID)).isNull();
    }

    @Test
    void requireScopeRejectsMissingScope() {
        var session = new OrganizationSetupLinkAppService.SetupSession("link-1", "org-1",
                Set.of(OrganizationSetupScope.DOMAINS), now.plusSeconds(3600), "owner");

        assertThatThrownBy(() -> service.requireScope(session, OrganizationSetupScope.LOGIN))
                .isInstanceOf(DomainForbiddenException.class);
    }

    @Test
    void requireSessionRejectsSuspendedOrganization() {
        OrganizationSetupLink link = OrganizationSetupLink.create("link-1", "org-1",
                "a".repeat(64), "DOMAINS", now.plusSeconds(3600), "owner", now.minusSeconds(60), "IT");
        link.markRedeemed(now.minusSeconds(10));
        when(links.findByOrganizationIdAndId("org-1", "link-1")).thenReturn(Optional.of(link));
        Organization organization = mock(Organization.class);
        when(organization.getStatus()).thenReturn(OrganizationStatus.SUSPENDED);
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        var httpSession = new org.springframework.mock.web.MockHttpSession();
        httpSession.setAttribute(OrganizationSetupLinkAppService.SESSION_LINK_ID, "link-1");
        httpSession.setAttribute(OrganizationSetupLinkAppService.SESSION_ORGANIZATION_ID, "org-1");

        assertThatThrownBy(() -> service.requireSession(httpSession))
                .isInstanceOf(DomainForbiddenException.class);
        assertThat(httpSession.getAttribute(OrganizationSetupLinkAppService.SESSION_LINK_ID)).isNull();
    }

    @Test
    void runScopedGrantsOnlySelectedScopeActions() {
        OrganizationSetupLink link = OrganizationSetupLink.create("link-1", "org-1",
                "a".repeat(64), "DOMAINS", now.plusSeconds(3600), "owner", now.minusSeconds(60), "IT");
        var session = new OrganizationSetupLinkAppService.SetupSession("link-1", "org-1",
                Set.of(OrganizationSetupScope.DOMAINS), link.getExpiresAt(), "owner");

        boolean allowed = service.runScoped(session, () -> {
            var context = SetupLinkAuthorizationContext.current();
            return context != null
                    && context.allows(com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_DOMAINS)
                    && !context.allows(com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS);
        });

        assertThat(allowed).isTrue();
        assertThat(SetupLinkAuthorizationContext.current()).isNull();
    }

    @Test
    void contextReturnsOverviewInsideScopedAuthorization() {
        OrganizationSetupLink link = OrganizationSetupLink.create("link-1", "org-1",
                "a".repeat(64), "DOMAINS", now.plusSeconds(3600), "owner", now.minusSeconds(60), "IT");
        var session = new OrganizationSetupLinkAppService.SetupSession("link-1", "org-1",
                Set.of(OrganizationSetupScope.DOMAINS), link.getExpiresAt(), "owner");
        when(overview.get(eq("org-1"), eq("owner"), any(), any())).thenAnswer(invocation -> {
            assertThat(SetupLinkAuthorizationContext.current()).isNotNull();
            return new OrganizationOnboardingOverviewResponse(
                    new OrganizationOnboardingOverviewResponse.Login(false, true, true, false, "acme", List.of()),
                    new OrganizationOnboardingOverviewResponse.Domains(false, 1L),
                    new OrganizationOnboardingOverviewResponse.Directory(false, false, false, false, false, List.of()),
                    new OrganizationOnboardingOverviewResponse.FirstLogin(false, true, 1L, 2L),
                    new OrganizationOnboardingOverviewResponse.Entitlements(false, true, List.of()),
                    new OrganizationOnboardingOverviewResponse.Policy("OPTIONAL", false, null, null, null, 0L),
                    List.of(new OrganizationOnboardingOverviewResponse.Goal("EMPLOYEE_LOGIN", "READY", null, null, false),
                            new OrganizationOnboardingOverviewResponse.Goal("DIRECTORY_SYNC", "READY", null, null, false)));
        });

        var context = service.context(session);

        assertThat(context.organizationSlug()).isEqualTo("acme");
        assertThat(context.scopes()).containsExactly("DOMAINS");
        assertThat(context.overview().domains()).isNotNull();
        assertThat(context.overview().login()).isNull();
        assertThat(context.overview().directory()).isNull();
        assertThat(context.overview().firstLogin()).isNull();
        assertThat(context.overview().entitlements()).isNull();
        assertThat(context.overview().policy()).isNull();
        assertThat(context.overview().goals()).isEmpty();
    }

    @Test
    void contextOnlyReturnsOverviewSectionsGrantedByScopes() {
        OrganizationSetupLink link = OrganizationSetupLink.create("link-1", "org-1",
                "a".repeat(64), "LOGIN,LOGIN_SECRETS", now.plusSeconds(3600), "owner", now.minusSeconds(60), "IT");
        var session = new OrganizationSetupLinkAppService.SetupSession("link-1", "org-1",
                Set.of(OrganizationSetupScope.LOGIN, OrganizationSetupScope.LOGIN_SECRETS), link.getExpiresAt(),
                "owner");
        when(overview.get(eq("org-1"), eq("owner"), any(), any())).thenReturn(
                new OrganizationOnboardingOverviewResponse(
                        new OrganizationOnboardingOverviewResponse.Login(false, true, true, true, "acme", List.of()),
                        new OrganizationOnboardingOverviewResponse.Domains(false, 1L),
                        new OrganizationOnboardingOverviewResponse.Directory(false, false, false, false, false, List.of()),
                        new OrganizationOnboardingOverviewResponse.FirstLogin(false, true, 1L, 2L),
                        new OrganizationOnboardingOverviewResponse.Entitlements(false, true, List.of()),
                        new OrganizationOnboardingOverviewResponse.Policy("OPTIONAL", false, null, null, null, 0L),
                        List.of(new OrganizationOnboardingOverviewResponse.Goal("EMPLOYEE_LOGIN", "READY", null, null, true),
                                new OrganizationOnboardingOverviewResponse.Goal("DIRECTORY_SYNC", "READY", null, null, true))));

        var context = service.context(session);

        assertThat(context.overview().login()).isNotNull();
        assertThat(context.overview().directory()).isNull();
        assertThat(context.overview().domains()).isNull();
        assertThat(context.overview().goals()).extracting(OrganizationOnboardingOverviewResponse.Goal::key)
                .containsExactly("EMPLOYEE_LOGIN");
    }
}
