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
import com.iflytek.skillhub.service.EnterpriseCasAuthService;
import com.iflytek.skillhub.service.EnterpriseLdapAuthService;
import com.iflytek.skillhub.service.EnterpriseLoginCallbackService;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore.Ticket;
import com.iflytek.skillhub.service.EnterpriseLoginStartService;
import com.iflytek.skillhub.service.OrganizationOidcSelfLinkService;
import com.iflytek.skillhub.repository.SamlOriginalAccountQueryRepository.Source;
import com.iflytek.skillhub.service.EnterpriseSamlFlowService;
import com.iflytek.skillhub.service.EnterpriseGatewayFlowService;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore;
import com.iflytek.skillhub.service.SamlOriginalAccountProofService;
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

@SpringBootTest(properties = {
        "skillhub.enterprise.oidc-callback-base-uri=https://skillhub.example.test/portal/",
        "skillhub.auth.enterprise.gateway.public-base-url=https://skillhub.example.test/portal",
        "skillhub.auth.enterprise.cas.public-base-url=https://skillhub.example.test/portal/"
})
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

    @MockitoBean
    private EnterpriseCasAuthService cas;

    @MockitoBean
    private EnterpriseLdapAuthService ldap;

    @MockitoBean
    private SamlOriginalAccountProofService originalProofs;

    @MockitoBean
    private EnterpriseSamlFlowService saml;

    @MockitoBean
    private EnterpriseGatewayFlowService gateway;

    @Test
    void gatewayHeadersNeverEstablishAnIdentityOrRedeemAChallenge() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me").header("X-Forwarded-User", "employee")
                        .header("X-Forwarded-Email", "employee@example.test").header("X-Forwarded-Roles", "ADMIN")
                        .header("X-Auth-Request-User", "employee").header("Cf-Access-Jwt-Assertion", "opaque"))
                .andExpect(status().isUnauthorized());
        String path = AUTH + "/gateway/handle-123/callback";
        String state = "s".repeat(43);
        for (var invalid : List.of(post(path).param("state", state).header("X-Assertion", "opaque"),
                post(path).queryParam("assertion", "opaque").param("state", state),
                post(path).param("assertion", "one", "two").param("state", state))) {
            mockMvc.perform(invalid.contentType(MediaType.APPLICATION_FORM_URLENCODED))
                    .andExpect(status().isSeeOther()).andExpect(header().string(HttpHeaders.LOCATION,
                            "/portal/login?enterpriseError=unavailable"));
        }
        verifyNoInteractions(gateway);
    }

    @Test
    void gatewayPostBindsTheOriginAndBrowserProofWithoutReplacingTheSession() throws Exception {
        String path = AUTH + "/gateway/handle-123/callback";
        String state = "s".repeat(43);
        String attempt = "gateway_" + "a".repeat(43);
        var ticket = new SamlBrowserTransactionStore.Ticket(attempt, "confirm-browser");
        String target = "/login/organization-confirmation?attempt=" + attempt;
        when(gateway.callback("handle-123", state, "original-browser", "opaque", "https://gateway.example.test"))
                .thenReturn(new EnterpriseGatewayFlowService.Callback(target, ticket, URI.create("https://hub.example.test/portal" + path)));
        var response = mockMvc.perform(post(path).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .cookie(new Cookie("SKILLHUB_GATEWAY_STATE_" + state, "original-browser"))
                        .header(HttpHeaders.ORIGIN, "https://gateway.example.test").param("state", state).param("assertion", "opaque"))
                .andExpect(status().isSeeOther()).andExpect(header().string(HttpHeaders.LOCATION, "/portal" + target))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer")).andReturn().getResponse();
        String confirmation = AUTH + "/gateway/confirmations/" + attempt;
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).anySatisfy(value -> assertThat(value)
                .contains("SKILLHUB_GATEWAY_CONFIRMATION=confirm-browser", "Path=/portal" + confirmation,
                        "SameSite=Lax", "Secure", "HttpOnly")).noneMatch(value -> value.startsWith("SESSION="));
        mockMvc.perform(post(confirmation + "/accept")).andExpect(status().is4xxClientError());
        mockMvc.perform(post(confirmation + "/cancel")).andExpect(status().is4xxClientError());
    }

    @Test
    void ldapBatchLoginRequiresCsrfAndShowsOnlyPublicConfirmationDetails() throws Exception {
        String attempt = "d" + "r".repeat(43);
        String path = AUTH + "/confirmation/" + attempt;
        mockMvc.perform(post(path + "/continue")).andExpect(status().isUnauthorized());
        mockMvc.perform(post(path + "/cancel")).andExpect(status().isUnauthorized());
        verifyNoInteractions(ldap);
        when(ldap.confirmation(eq(attempt), any())).thenReturn(new EnterpriseLdapAuthService.Confirmation("Acme", "staff"));
        when(ldap.confirm(eq(attempt), any())).thenReturn("/dashboard");
        when(ldap.cancel(eq(attempt), any())).thenReturn("/login");
        mockMvc.perform(get(path)).andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.protocol").value("LDAP"))
                .andExpect(jsonPath("$.data.accountName").value("staff"))
                .andExpect(jsonPath("$.data.linking").value(false))
                .andExpect(jsonPath("$.data.subject").doesNotExist());
        mockMvc.perform(post(path + "/continue").with(csrf().asHeader())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.redirectTo").value("/dashboard"));
        for (String action : List.of("cancel", "switch-account")) {
            mockMvc.perform(post(path + "/" + action).with(csrf().asHeader())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.redirectTo").value("/login"));
        }
        verifyNoInteractions(cas, callback);
    }

    @Test
    void authenticatedSelfLinkEndpointsUseCsrfAndTheExistingCallbackCookiePath() throws Exception {
        String link = "/api/v1/organizations/org-1/oidc-link";
        var body = """
                {"publicHandle":"connection","password":"fixture-password"}
                """;
        var transaction = new EnterpriseLoginStartService.EnterpriseLoginTransaction(
                "state", "connection", "conn-1", "org-1", "revision", "nonce", "verifier", "browser-binding",
                "https://skillhub.example.test/portal/api/v1/auth/enterprise/connection/callback",
                "/dashboard/organizations", null, null);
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
    void originalAccountCallbackResumesOnlyTheProvenTargetAndExpiresOnlyItsOwnCookie() throws Exception {
        String state = "r" + "a".repeat(43);
        String cookie = EnterpriseLoginDiscoveryController.PROOF_BINDING + state;
        var actor = new OrganizationOidcSelfLinkService.ActorProof("user", "member", 2L, "session", java.time.Instant.now());
        var target = new SamlOriginalAccountProofService.Binding("org", "target", "revision", null, 1L, actor);
        var source = new Source("source", "oidc-revision", 1L, "identity");
        var proof = new SamlOriginalAccountProofService.Proof(target, SamlOriginalAccountProofService.Method.OIDC, source);
        URI idp = URI.create("https://saml.example.test/login");
        var start = new EnterpriseSamlFlowService.Start(idp, URI.create("https://hub.example.test/portal/api/v1/auth/enterprise/saml/target/acs"),
                new SamlBrowserTransactionStore.Ticket("fresh-saml-transaction", "saml-browser-cookie"));
        when(originalProofs.finishOidc(eq("source"), eq(state), eq("code"), eq("original-cookie"), any())).thenReturn(proof);
        when(saml.startProvenLink(eq("org"), eq("target"), eq("revision"), eq(proof), any())).thenReturn(start);
        var response = mockMvc.perform(get(AUTH + "/source/callback").with(user("employee"))
                        .param("state", state).param("code", "code").cookie(new Cookie(cookie, "original-cookie")))
                .andExpect(status().is3xxRedirection()).andExpect(header().string(HttpHeaders.LOCATION, idp.toString()))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store")).andReturn().getResponse();
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE))
                .anySatisfy(value -> assertThat(value).contains(cookie + "=;", "Max-Age=0", "Path=/portal" + AUTH + "/source/callback"))
                .anySatisfy(value -> assertThat(value).contains("saml-browser-cookie"));
        verifyNoInteractions(callback);
    }

    @Test
    void rejectedOriginalAccountProofReturnsToOrganizationsWithoutOrdinaryLoginOrSamlStart() throws Exception {
        String state = "r" + "b".repeat(43);
        when(originalProofs.finishOidc(eq("source"), eq(state), eq("code"), eq("other-cookie"), any()))
                .thenThrow(new IllegalStateException());
        var response = mockMvc.perform(get(AUTH + "/source/callback").with(user("employee"))
                        .param("state", state).param("code", "code")
                        .cookie(new Cookie(EnterpriseLoginDiscoveryController.PROOF_BINDING + state, "other-cookie")))
                .andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION, "/portal/dashboard/organizations?samlLink=unavailable"))
                .andReturn().getResponse();
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).noneMatch(value -> value.contains("SKILLHUB_OIDC_PROOF_"));
        verifyNoInteractions(callback, saml);
    }

    @Test
    void browserCanReadConfirmationWithNoSessionAndOnlyContinueWithCsrf() throws Exception {
        when(callback.confirmation(eq(ATTEMPT), eq(BINDING), any()))
                .thenReturn(new EnterpriseLoginCallbackService.Confirmation("Example Organization", "alice", false, "OIDC", "/dashboard"));
        when(callback.confirm(eq(ATTEMPT), eq(BINDING), any())).thenReturn("/dashboard");

        mockMvc.perform(get(CONFIRM).cookie(new Cookie(COOKIE_NAME, BINDING)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.organizationName").value("Example Organization"))
                .andExpect(jsonPath("$.data.accountName").value("alice"))
                .andExpect(jsonPath("$.data.linking").value(false))
                .andExpect(jsonPath("$.data.protocol").value("OIDC"))
                .andExpect(jsonPath("$.data.destination").value("/dashboard"))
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

    @Test
    void casRedirectsUsePerStateCookiesAndRemoveCallbackQueryFromTheBrowser() throws Exception {
        String path = AUTH + "/cas/connection";
        String state = "c" + "s".repeat(43);
        String nextState = "c" + "t".repeat(43);
        String attempt = "c" + "a".repeat(43);
        String cookiePrefix = "SKILLHUB_CAS_STATE_";
        URI callbackUri = URI.create("https://skillhub.example.test/portal" + path + "/callback");
        URI loginUri = URI.create("https://idp.example.test/cas/login?service=trusted-callback");
        when(cas.start("connection", "/dashboard")).thenReturn(
                new EnterpriseCasAuthService.StartResult(loginUri, callbackUri, new Ticket(state, BINDING)),
                new EnterpriseCasAuthService.StartResult(loginUri, callbackUri, new Ticket(nextState, BINDING)));
        when(cas.callback(eq("connection"), eq(state), eq("ST-cas-secret"), eq(BINDING), any()))
                .thenReturn(new EnterpriseCasAuthService.CallbackResult(callbackUri, new Ticket(attempt, BINDING)));

        for (String expectedState : List.of(state, nextState)) {
            var started = mockMvc.perform(get(path + "/start").param("returnTo", "/dashboard"))
                    .andExpect(status().isFound()).andExpect(header().string(HttpHeaders.LOCATION, loginUri.toString()))
                    .andReturn().getResponse();
            assertThat(started.getHeaders(HttpHeaders.SET_COOKIE)).anySatisfy(value -> assertThat(value).contains(
                    cookiePrefix + expectedState + "=" + BINDING, "Path=/portal" + path + "/callback",
                    "HttpOnly", "Secure", "SameSite=Lax"));
        }

        var result = mockMvc.perform(get(path + "/callback").param("state", state).param("ticket", "ST-cas-secret")
                        .cookie(new Cookie(cookiePrefix + state, BINDING), new Cookie(cookiePrefix + nextState, "other")))
                .andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION, "/portal/login/organization-confirmation?attempt=" + attempt))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andReturn();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .noneMatch(value -> value.contains(nextState) || value.contains("ST-cas-secret"))
                .anySatisfy(value -> assertThat(value).contains(cookiePrefix + state + "=;", "Max-Age=0"))
                .anySatisfy(value -> assertThat(value).contains("SKILLHUB_CAS_CONFIRMATION=" + BINDING,
                        "Path=/portal" + AUTH + "/confirmation/" + attempt, "HttpOnly", "Secure", "SameSite=Lax"));
    }

    @Test
    void casCallbackRejectsDuplicateParametersWithoutLookingUpBrowserState() throws Exception {
        String callback = AUTH + "/cas/connection/callback";
        String state = "c" + "s".repeat(43);
        var cookie = new Cookie("SKILLHUB_CAS_STATE_" + state, BINDING);
        mockMvc.perform(get(callback).param("state", state, state).param("ticket", "ST-one").cookie(cookie))
                .andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION, "/portal/login?enterpriseError=unavailable"));
        mockMvc.perform(get(callback).param("state", state).param("ticket", "ST-one", "ST-two").cookie(cookie))
                .andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION, "/portal/login?enterpriseError=unavailable"));
        verifyNoInteractions(cas);
    }

    @Test
    void casConfirmationAndPrepareRequireCsrfAndUseTheirOwnBinding() throws Exception {
        String attempt = "l" + "a".repeat(43);
        String confirm = AUTH + "/confirmation/" + attempt;
        String link = "/api/v1/organizations/org-1/cas-self-link";
        String prepare = link + "/connection-1/prepare";
        String state = "l" + "s".repeat(43);
        String password = "fixture-password";
        String json = "{\"currentPassword\":\"" + password + "\"}";
        Cookie binding = new Cookie("SKILLHUB_CAS_CONFIRMATION", BINDING);

        mockMvc.perform(get(link + "/options")).andExpect(status().isUnauthorized());
        mockMvc.perform(post(prepare).with(user("employee")).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(confirm + "/continue").cookie(binding)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(confirm + "/cancel").cookie(binding)).andExpect(status().isUnauthorized());
        verifyNoInteractions(cas);

        when(cas.linkOptions(eq("org-1"), any())).thenReturn(List.of(new EnterpriseCasAuthService.CasSelfLinkOption(
                "connection-1", "Example CAS")));
        when(cas.prepareLink(eq("org-1"), eq("connection-1"), eq(password), any())).thenReturn(
                new EnterpriseCasAuthService.StartResult(URI.create("https://cas.example.test/login"),
                        URI.create("https://skillhub.example.test/portal" + AUTH + "/cas/connection/callback"),
                        new Ticket(state, BINDING)));
        when(cas.confirmation(eq(attempt), eq(BINDING), any())).thenReturn(
                new EnterpriseCasAuthService.Confirmation("Example Organization", "cas-user", true, "Platform User"));
        when(cas.confirm(eq(attempt), eq(BINDING), any())).thenReturn("/dashboard/organizations?casLink=linked");

        mockMvc.perform(get(link + "/options").with(user("employee"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].connectionId").value("connection-1"));
        mockMvc.perform(post(prepare).with(user("employee")).with(csrf().asHeader())
                        .contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authorizationUrl").value("https://cas.example.test/login"))
                .andExpect(jsonPath("$.data.currentPassword").doesNotExist());
        mockMvc.perform(get(confirm).cookie(binding, new Cookie(COOKIE_NAME, "oidc-proof")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.protocol").value("CAS"))
                .andExpect(jsonPath("$.data.accountName").value("cas-user"))
                .andExpect(jsonPath("$.data.platformAccountName").value("Platform User"))
                .andExpect(jsonPath("$.data.subject").doesNotExist());
        var confirmed = mockMvc.perform(post(confirm + "/continue").with(csrf().asHeader()).cookie(binding))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.redirectTo").value("/dashboard/organizations?casLink=linked"))
                .andReturn().getResponse();
        assertThat(confirmed.getHeaders(HttpHeaders.SET_COOKIE)).anySatisfy(value -> assertThat(value).contains(
                "SKILLHUB_CAS_CONFIRMATION=;", "Path=/portal" + confirm, "Max-Age=0"));
        verifyNoInteractions(callback);
    }
}
