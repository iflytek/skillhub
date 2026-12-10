package com.iflytek.skillhub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.iflytek.skillhub.dto.OrganizationOidcLinkOptionsResponse;
import com.iflytek.skillhub.service.EnterpriseLoginCallbackService;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.Ticket;
import com.iflytek.skillhub.service.EnterpriseLoginStartService;
import com.iflytek.skillhub.service.OrganizationOidcSelfLinkService;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "skillhub.enterprise.oidc-callback-base-uri=https://skillhub.example.test/portal/")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EnterpriseLoginConfirmationControllerTest {
    private static final String AUTH = "/api/v1/auth/enterprise";
    private static final String ATTEMPT = "a" + "a".repeat(43);
    private static final String CONFIRM = AUTH + "/confirmation/" + ATTEMPT;
    private static final String BINDING = "confirmation-binding";
    private static final String COOKIE_NAME = "__Secure-SKILLHUB_ENT_CONFIRMATION";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private EnterpriseLoginStartService start;

    @MockitoBean
    private EnterpriseLoginCallbackService callback;

    @MockitoBean
    private OrganizationOidcSelfLinkService selfLinks;

    @Test
    void authenticatedSelfLinkEndpointsUseCsrfAndTheExistingCallbackCookiePath() throws Exception {
        String link = "/api/v1/organizations/org-1/oidc-link";
        var body = """
                {"publicHandle":"connection","password":"fixture-password"}
                """;
        var transaction = new EnterpriseLoginStartService.EnterpriseLoginTransaction(
                "state", "connection", "conn-1", "org-1", "revision", "nonce", "verifier", "browser-binding",
                "https://skillhub.example.test/portal/api/v1/auth/enterprise/connection/callback",
                "/dashboard/organizations", null);
        when(selfLinks.options(eq("org-1"), any())).thenReturn(new OrganizationOidcLinkOptionsResponse(
                List.of(new OrganizationOidcLinkOptionsResponse.Connection("connection", "Company sign-in"))));
        when(selfLinks.start(eq("org-1"), eq("connection"), eq("fixture-password"), any()))
                .thenReturn(new EnterpriseLoginStartService.StartResult(
                        URI.create("https://idp.example.test/authorize"), "browser-binding", transaction));

        mockMvc.perform(get(link + "/options")).andExpect(status().isUnauthorized());
        mockMvc.perform(post(link + "/start").with(user("employee"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(selfLinks);
        mockMvc.perform(get(link + "/options").with(user("employee")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.connections[0].publicHandle").value("connection"))
                .andExpect(jsonPath("$.data.connections[0].displayName").value("Company sign-in"))
                .andExpect(jsonPath("$.data.connections[0].clientSecret").doesNotExist());
        var response = mockMvc.perform(post(link + "/start").with(user("employee")).with(csrf().asHeader())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authorizationUrl").value("https://idp.example.test/authorize"))
                .andExpect(jsonPath("$.data.password").doesNotExist())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn().getResponse();
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE))
                .anySatisfy(cookie -> assertThat(cookie).contains("SKILLHUB_ENT_BINDING=browser-binding",
                        "Path=/portal" + AUTH + "/connection", "HttpOnly", "Secure", "SameSite=Lax"));
    }

    @Test
    void callbackPreservesTheDeploymentPrefixAndMovesOnlyPendingBindingToTheBrowser() throws Exception {
        when(start.start("connection", null, false)).thenReturn(new EnterpriseLoginStartService.StartResult(
                URI.create("https://idp.example.test/authorize"), "old-browser-binding", null));
        when(callback.prepare(eq("connection"), eq("state"), eq("code"), eq("old-browser-binding"), any()))
                .thenReturn(new Ticket(ATTEMPT, BINDING));

        var startResponse = mockMvc.perform(get(AUTH + "/connection/start"))
                .andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION, "https://idp.example.test/authorize"))
                .andReturn().getResponse();
        assertThat(startResponse.getHeaders(HttpHeaders.SET_COOKIE)).filteredOn(cookie -> cookie.startsWith("SKILLHUB_ENT_"))
                .singleElement().asString()
                .contains("SKILLHUB_ENT_BINDING=old-browser-binding", "Path=/portal" + AUTH + "/connection",
                        "HttpOnly", "Secure", "SameSite=Lax");

        var result = mockMvc.perform(get(AUTH + "/connection/callback").param("state", "state").param("code", "code")
                        .cookie(new Cookie("SKILLHUB_ENT_BINDING", "old-browser-binding")))
                .andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION, "/portal/login/organization-confirmation?attempt=" + ATTEMPT))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andReturn();

        // Other MockMvc scenarios can initialize a CSRF-only session. The callback must not authenticate it.
        var callbackSession = result.getRequest().getSession(false);
        if (callbackSession != null) {
            assertThat(callbackSession.getAttribute("platformPrincipal")).isNull();
            assertThat(callbackSession.getAttribute(
                    org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY))
                    .isNull();
        }
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .filteredOn(cookie -> cookie.startsWith("SKILLHUB_ENT_") || cookie.startsWith(COOKIE_NAME))
                .hasSize(2)
                .anySatisfy(cookie -> assertThat(cookie).contains("SKILLHUB_ENT_BINDING=;", "Path=/portal" + AUTH + "/connection", "Max-Age=0"))
                .anySatisfy(cookie -> assertThat(cookie).contains(COOKIE_NAME + "=" + BINDING, "Path=/portal" + CONFIRM,
                        "Max-Age=300", "HttpOnly", "Secure", "SameSite=Lax"));
    }

    @Test
    void browserCanReadConfirmationWithNoSessionAndOnlyContinueWithCsrf() throws Exception {
        when(callback.confirmation(eq(ATTEMPT), eq(BINDING), any()))
                .thenReturn(new EnterpriseLoginCallbackService.Confirmation("Example Organization", "alice", false));
        when(callback.confirm(eq(ATTEMPT), eq(BINDING), any())).thenReturn("/dashboard");

        mockMvc.perform(get(CONFIRM).cookie(new Cookie(COOKIE_NAME, BINDING)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.organizationName").value("Example Organization"))
                .andExpect(jsonPath("$.data.accountName").value("alice"))
                .andExpect(jsonPath("$.data.linking").value(false))
                .andExpect(jsonPath("$.data.subject").doesNotExist());

        var response = mockMvc.perform(post(CONFIRM + "/continue").cookie(new Cookie(COOKIE_NAME, BINDING))
                        .with(csrf().asHeader()))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.redirectTo").value("/dashboard"))
                .andReturn().getResponse();

        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE))
                .anySatisfy(cookie -> assertThat(cookie).contains(COOKIE_NAME + "=;", "Path=/portal" + CONFIRM, "Max-Age=0"));
    }

    @Test
    void browserActionsRejectRequestsWithoutCsrfBeforeReadingThePendingIdentity() throws Exception {
        for (String action : new String[] {"continue", "switch-account", "cancel"}) {
            mockMvc.perform(post(CONFIRM + "/" + action).cookie(new Cookie(COOKIE_NAME, BINDING)))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value(401));
        }
        verifyNoInteractions(callback);
    }
}
