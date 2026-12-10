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

import com.iflytek.skillhub.service.EnterpriseSamlFlowService;
import com.iflytek.skillhub.service.EnterpriseSamlFlowService.Callback;
import com.iflytek.skillhub.service.EnterpriseSamlFlowService.Start;
import com.iflytek.skillhub.service.SamlBrowserTransactionStore.Ticket;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "skillhub.auth.enterprise.saml.public-base-url=https://skillhub.example.test/portal")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EnterpriseSamlAuthControllerTest {
    static final String HANDLE = "7a10f042-5348-4c77-8e5c-a6ec02b4083c";
    static final String API = "/api/v1/auth/enterprise/saml/";
    static final String ACS = API + HANDLE + "/acs";
    static final URI PUBLIC_ACS = URI.create("https://skillhub.example.test/portal" + ACS);
    static final String RELAY = "r".repeat(43);
    static final String ATTEMPT = "saml_" + "a".repeat(43);
    static final String COOKIE = "SKILLHUB_SAML_STATE_" + RELAY;
    @Autowired MockMvc mvc;
    @MockitoBean EnterpriseSamlFlowService flow;

    @Test
    void relayCookieIsScopedToTheHttpsAcsAndCrossSiteFormNeedsNoPlatformSession() throws Exception {
        URI idp = URI.create("https://sso.example.test/saml");
        when(flow.startLogin(eq(HANDLE), eq("/private/skill"), any()))
                .thenReturn(new Start(idp, PUBLIC_ACS, new Ticket(RELAY, "browser-proof")));
        var start = mvc.perform(get(API + HANDLE + "/start").param("returnTo", "/private/skill"))
                .andExpect(status().isSeeOther()).andExpect(header().string(HttpHeaders.LOCATION, idp.toString()))
                .andReturn().getResponse();
        assertThat(start.getHeaders(HttpHeaders.SET_COOKIE)).anySatisfy(value -> assertThat(value)
                .contains(COOKIE + "=browser-proof", "Path=/portal" + ACS, "SameSite=None", "Secure", "HttpOnly"));
        String landing = "/login/organization-confirmation?attempt=" + ATTEMPT;
        when(flow.callback(HANDLE, RELAY, "browser-proof", "posted-assertion"))
                .thenReturn(new Callback(landing, new Ticket(ATTEMPT, "confirmation-proof"), PUBLIC_ACS));
        var acs = mvc.perform(post(ACS).header(HttpHeaders.ORIGIN, "https://sso.example.test")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).cookie(new Cookie(COOKIE, "browser-proof"))
                        .param("RelayState", RELAY).param("SAMLResponse", "posted-assertion"))
                .andExpect(status().isSeeOther()).andExpect(header().string(HttpHeaders.LOCATION, "/portal" + landing))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer")).andReturn().getResponse();
        assertThat(acs.getHeaders(HttpHeaders.SET_COOKIE)).anySatisfy(value -> assertThat(value)
                .contains("SKILLHUB_SAML_CONFIRMATION=confirmation-proof", "Path=/portal" + API + "confirmations/" + ATTEMPT,
                        "SameSite=Lax", "Secure", "HttpOnly"));
        assertThat(acs.getHeaders(HttpHeaders.SET_COOKIE)).noneMatch(value -> value.startsWith("SESSION="));
    }

    @Test
    void wrongBindingOrMalformedTransportNeverCreatesAConfirmation() throws Exception {
        mvc.perform(get(ACS)).andExpect(status().isMethodNotAllowed());
        mvc.perform(post(ACS).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnsupportedMediaType());
        for (var post : java.util.List.of(post(ACS).queryParam("RelayState", RELAY),
                post(ACS).param("RelayState", RELAY, RELAY), post(ACS).param("RelayState", RELAY).param("extra", "x"))) {
            mvc.perform(post.contentType(MediaType.APPLICATION_FORM_URLENCODED).param("SAMLResponse", "example"))
                    .andExpect(status().isSeeOther()).andExpect(header().string(HttpHeaders.LOCATION,
                            "/portal/login?enterpriseError=unavailable"));
        }
        verifyNoInteractions(flow);
    }

    @Test
    void approveCancelAndAuthenticatedStartsRetainCsrfAndNoStore() throws Exception {
        String confirmation = API + "confirmations/" + ATTEMPT;
        mvc.perform(post(confirmation + "/accept")).andExpect(status().is4xxClientError());
        mvc.perform(post(confirmation + "/cancel")).andExpect(status().is4xxClientError());
        mvc.perform(post("/api/v1/organizations/org/saml-self-link/target/prepare").with(user("employee"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"method\":\"OIDC\"}"))
                .andExpect(status().is4xxClientError());
        mvc.perform(post("/api/v1/organizations/org/saml-connections/target/trial").with(user("admin"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":\"r\"}"))
                .andExpect(status().is4xxClientError());
        verifyNoInteractions(flow);
        when(flow.accept(eq(ATTEMPT), eq("original-browser"), any())).thenReturn("/private/skill");
        mvc.perform(post(confirmation + "/accept").with(csrf().asHeader())
                        .cookie(new Cookie("SKILLHUB_SAML_CONFIRMATION", "original-browser")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.returnTo").value("/private/skill"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
    }
}
