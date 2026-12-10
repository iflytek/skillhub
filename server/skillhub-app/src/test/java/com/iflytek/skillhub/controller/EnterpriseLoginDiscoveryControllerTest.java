package com.iflytek.skillhub.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.iflytek.skillhub.auth.settings.LocalAuthSettings;
import com.iflytek.skillhub.auth.settings.LocalAuthSettingsService;
import com.iflytek.skillhub.domain.organization.OrganizationDomainLookupService;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {
        "skillhub.ratelimit.categories.enterprise-discovery.anonymous=1",
        "skillhub.ratelimit.categories.enterprise-discovery.window-seconds=30",
        "skillhub.ratelimit.trusted-proxies[0]=192.0.2.10/32"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EnterpriseLoginDiscoveryControllerTest {
    @Autowired private MockMvc mvc;
    @MockitoSpyBean private OrganizationDomainLookupService domains;
    @MockitoSpyBean private OrganizationMembershipRepository memberships;
    @MockitoSpyBean private UserAccountRepository accounts;
    @MockitoBean private LocalAuthSettingsService authSettings;

    @BeforeEach
    void enableLocalLogin() {
        when(authSettings.current()).thenReturn(new LocalAuthSettings(1L, true, false, 0L, null));
    }

    @Test
    void emailBudgetPrecedesLookupAndShortNameLinksStayAvailable() throws Exception {
        clearInvocations(memberships, accounts);
        mvc.perform(request("192.0.2.1", "{\"emailDomain\":\"first.example\"}"))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.organizations").isEmpty())
                .andExpect(result -> assertThat(result.getRequest().getSession(false)).isNull());
        verifyNoInteractions(memberships, accounts);
        mvc.perform(request("192.0.2.1", "{\"emailDomain\":\"next.example\"}")
                        .header("X-Real-IP", "198.51.100.3").header("X-Forwarded-For", "198.51.100.3"))
                .andExpect(status().isTooManyRequests()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "30")).andExpect(jsonPath("$.code").value(429));
        verify(domains, never()).findDiscoverableOrganization("next.example");
        mvc.perform(request("192.0.2.1", "{\"identifier\":\"unknown\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.organizations").isEmpty());
    }

    @Test
    void configuredIngressCanIdentifySeparateClients() throws Exception {
        String body = "{\"emailDomain\":\"ingress.example\"}";
        mvc.perform(request("192.0.2.10", body).header("X-Real-IP", "198.51.100.1")).andExpect(status().isOk());
        mvc.perform(request("192.0.2.10", body).header("X-Real-IP", "198.51.100.2")).andExpect(status().isOk());
        mvc.perform(request("192.0.2.10", body).header("X-Real-IP", "198.51.100.1")).andExpect(status().isTooManyRequests());
    }

    @Test
    void ambiguousEmptyAndFullAddressInputsReceiveGenericUncachedErrors() throws Exception {
        mvc.perform(request("192.0.2.2", "{\"identifier\":\"acme\",\"emailDomain\":\"acme.example\"}"))
                .andExpect(status().isBadRequest()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
        verify(domains, never()).findDiscoverableOrganization("acme.example");
        mvc.perform(request("192.0.2.3", "{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400));
        mvc.perform(request("192.0.2.4", "{\"emailDomain\":\"employee@acme.example\"}"))
                .andExpect(status().isBadRequest()).andExpect(content().string(not(containsString("employee"))))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
        mvc.perform(request("192.0.2.5", "{"))
                .andExpect(status().isBadRequest()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
    }

    private static MockHttpServletRequestBuilder request(String peer, String body) {
        return post("/api/v1/auth/enterprise/discovery").with(request -> {
            request.setRemoteAddr(peer);
            return request;
        }).contentType(MediaType.APPLICATION_JSON).content(body);
    }
}
