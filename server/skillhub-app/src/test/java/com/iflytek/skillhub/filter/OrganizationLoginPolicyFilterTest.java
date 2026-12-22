package com.iflytek.skillhub.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.iflytek.skillhub.auth.policy.OrganizationLoginPolicy;
import com.iflytek.skillhub.auth.policy.OrganizationLoginPolicyRepository;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import jakarta.servlet.FilterChain;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class OrganizationLoginPolicyFilterTest {
    private final OrganizationLoginPolicyRepository policies = mock(OrganizationLoginPolicyRepository.class);
    private final OrganizationRepository organizations = mock(OrganizationRepository.class);
    private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
    private final OrganizationLoginPolicyFilter filter;

    OrganizationLoginPolicyFilterTest() {
        StaticMessageSource messages = new StaticMessageSource();
        messages.addMessage("error.auth.organization.enterpriseLoginRequired", java.util.Locale.ENGLISH,
                "Enterprise login required");
        Clock clock = Clock.fixed(Instant.parse("2026-12-21T10:00:00Z"), ZoneOffset.UTC);
        ApiResponseFactory responses = new ApiResponseFactory(messages, clock, new RequestIdAccessor());
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        filter = new OrganizationLoginPolicyFilter(policies, organizations, jdbc, responses, mapper);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void rejectsLocalSessionForRequiredOrganization() throws Exception {
        Organization organization = mock(Organization.class);
        when(organization.getSlug()).thenReturn("acme");
        when(organizations.findById("org-1")).thenReturn(Optional.of(organization));
        when(policies.findById("org-1")).thenReturn(Optional.of(
                OrganizationLoginPolicy.required("org-1", "owner", Instant.now())));
        setPrincipal("local");
        MockHttpServletRequest request = request(new MockHttpSession());
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean invoked = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> invoked.set(true));

        assertThat(invoked).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("enterpriseLoginRequired");
        assertThat(response.getContentAsString()).contains("acme");
    }

    @Test
    void allowsEnterpriseSessionForRequiredOrganization() throws Exception {
        when(policies.findById("org-1")).thenReturn(Optional.of(
                OrganizationLoginPolicy.required("org-1", "owner", Instant.now())));
        setPrincipal("enterprise-oidc:conn-1");
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("enterprise.organizationId", "org-1");
        MockHttpServletRequest request = request(session);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean invoked = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> invoked.set(true));

        assertThat(invoked).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void leavesOptionalPolicyAndOtherOrganizationsAlone() throws Exception {
        when(policies.findById("org-1")).thenReturn(Optional.of(
                OrganizationLoginPolicy.optional("org-1", "owner", Instant.now())));
        setPrincipal("local");
        AtomicBoolean invoked = new AtomicBoolean(false);
        filter.doFilter(request(new MockHttpSession()), new MockHttpServletResponse(),
                (req, res) -> invoked.set(true));
        assertThat(invoked).isTrue();
    }

    @Test
    void rejectsPublicOAuthAndOtherOrganizationSessionsForRequiredOrganization() throws Exception {
        when(policies.findById("org-1")).thenReturn(Optional.of(
                OrganizationLoginPolicy.required("org-1", "owner", Instant.now())));
        setPrincipal("google");
        MockHttpServletRequest request = request(new MockHttpSession());
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean invoked = new AtomicBoolean(false);
        filter.doFilter(request, response, (req, res) -> invoked.set(true));
        assertThat(invoked).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);

        setPrincipal("enterprise-oidc:conn-other");
        MockHttpSession other = new MockHttpSession();
        other.setAttribute("enterprise.organizationId", "org-2");
        MockHttpServletResponse otherResponse = new MockHttpServletResponse();
        AtomicBoolean otherInvoked = new AtomicBoolean(false);
        filter.doFilter(request(other), otherResponse, (req, res) -> otherInvoked.set(true));
        assertThat(otherInvoked).isFalse();
        assertThat(otherResponse.getStatus()).isEqualTo(403);
    }

    @Test
    void rejectsMappedTeamNamespaceForLocalSession() throws Exception {
        when(jdbc.queryForList(anyString(), any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class)))
                .thenReturn(java.util.List.of(java.util.Map.of(
                        "organization_id", "org-1", "organization_slug", "acme")));
        setPrincipal("local");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/namespaces/team-space");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean invoked = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> invoked.set(true));

        assertThat(invoked).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("enterpriseLoginRequired");
    }

    @Test
    void leavesApiTokenRequestsToExistingTokenAndMembershipRules() throws Exception {
        when(policies.findById("org-1")).thenReturn(Optional.of(
                OrganizationLoginPolicy.required("org-1", "owner", Instant.now())));
        setPrincipal("api_token");
        AtomicBoolean invoked = new AtomicBoolean(false);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request(new MockHttpSession()), response, (req, res) -> invoked.set(true));
        assertThat(invoked).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void rejectsSkillAndSuiteNamespaceAccessForLocalSession() throws Exception {
        when(jdbc.queryForList(anyString(), any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class)))
                .thenReturn(java.util.List.of(java.util.Map.of(
                        "organization_id", "org-1", "organization_slug", "acme")));
        setPrincipal("local");
        for (String path : java.util.List.of(
                "/api/v1/skills/team-space/demo-skill",
                "/api/web/skills/team-space/demo-skill/download",
                "/api/v1/suites/team-space/demo-suite")) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
            MockHttpServletResponse response = new MockHttpServletResponse();
            AtomicBoolean invoked = new AtomicBoolean(false);
            filter.doFilter(request, response, (req, res) -> invoked.set(true));
            assertThat(invoked).isFalse();
            assertThat(response.getStatus()).isEqualTo(403);
        }
    }

    private MockHttpServletRequest request(MockHttpSession session) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET",
                "/api/v1/organizations/org-1/onboarding-overview");
        request.setSession(session);
        return request;
    }

    private void setPrincipal(String provider) {
        PlatformPrincipal principal = new PlatformPrincipal("user-1", "User", "user@example.com", null,
                provider, Set.of("USER"));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, java.util.List.of()));
    }
}
