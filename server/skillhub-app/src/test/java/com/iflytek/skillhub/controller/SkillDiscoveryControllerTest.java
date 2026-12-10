package com.iflytek.skillhub.controller;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.ratelimit.RateLimiter;
import com.iflytek.skillhub.dto.SkillDiscoveryRequest;
import com.iflytek.skillhub.dto.SkillDiscoveryResponse;
import com.iflytek.skillhub.service.SkillDiscoveryAppService;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "skillhub.discovery.enabled=true")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SkillDiscoveryControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean SkillDiscoveryAppService search;
    @MockitoBean NamespaceMemberRepository members;
    @MockitoBean RateLimiter limiter;

    @BeforeEach
    void allowQuota() {
        when(limiter.tryAcquire(anyString(), anyInt(), anyInt())).thenReturn(true);
    }

    private MockHttpServletRequestBuilder request(String json) {
        return post("/api/v1/skills/discover").contentType("application/json").content(json);
    }

    private MockHttpServletRequestBuilder session(String json) {
        var user = new PlatformPrincipal("reader", "Reader", null, null, null, Set.of("USER"));
        var auth = new UsernamePasswordAuthenticationToken(user, null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
        return request(json).cookie(new Cookie("SESSION", "test-session")).with(authentication(auth));
    }

    @Test
    void requiresAuthenticationAndSessionCsrf() throws Exception {
        mvc.perform(request("{\"task\":\"agenda\"}")).andExpect(status().isUnauthorized());
        mvc.perform(session("{\"task\":\"agenda\"}")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.msg").value("Session expired"));
        mvc.perform(session("{\"task\":\"agenda\"}").with(csrf().useInvalidToken())).andExpect(status().isForbidden());
        verifyNoInteractions(search);
    }

    @Test
    void appliesDefaultsAndReturnsEmptySuccess() throws Exception {
        when(search.discover(eq(new SkillDiscoveryRequest("agenda", 8, null, null, "all", 100, null)), eq("reader"), any(), any()))
                .thenReturn(new SkillDiscoveryResponse(List.of(), null));
        mvc.perform(session("{\"task\":\"  agenda  \"}").with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
    }

    @ParameterizedTest
    @ValueSource(strings = {"skill:read", "skill:manage"})
    void requiresReadScopeForApiTokens(String scope) throws Exception {
        var user = new PlatformPrincipal("reader", "Reader", null, null, "api_token", Set.of("USER"));
        var auth = new UsernamePasswordAuthenticationToken(user, null, List.of(new SimpleGrantedAuthority("SCOPE_" + scope)));
        var post = request("{\"task\":\"agenda\"}").with(authentication(auth));
        if (scope.equals("skill:read")) {
            when(search.discover(any(), eq("reader"), any(), any())).thenReturn(new SkillDiscoveryResponse(List.of(), null));
            mvc.perform(post).andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        } else {
            mvc.perform(post).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(403));
            verifyNoInteractions(search);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"task\":\"  \"}", "{\"task\":1}", "{\"task\":\"x\",\"limit\":0}",
            "{\"task\":\"x\",\"limit\":21}", "{\"task\":\"x\",\"limit\":1.5}", "{\"task\":\"x\",\"limit\":\"2\"}",
            "{\"task\":\"x\",\"source\":\"elsewhere\"}", "{\"task\":\"x\",\"topK\":9}", "{\"task\":\"x\",\"topK\":501}",
            "{\"task\":\"x\",\"topK\":10.5}", "{\"task\":\"x\",\"cursor\":7}", "{\"task\":\"x\",\"cursor\":\"\"}"})
    void invalidInputReturnsBadRequest(String json) throws Exception {
        mvc.perform(session(json).with(csrf())).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400));
        verifyNoInteractions(search);
    }

    @Test
    void returnsContinuationEvenForAnEmptyPage() throws Exception {
        String previous = "20." + "a".repeat(64);
        String next = "40." + "b".repeat(64);
        when(search.discover(eq(new SkillDiscoveryRequest("agenda", 20, null, "team", "platform", 500, previous)),
                eq("reader"), any(), any())).thenReturn(new SkillDiscoveryResponse(List.of(), next));
        mvc.perform(session("""
                {"task":"agenda","limit":20,"namespace":"team","source":"platform","topK":500,"cursor":"%s"}
                """.formatted(previous)).with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty()).andExpect(jsonPath("$.data.nextCursor").value(next));
    }

    @Test
    void sharesAuthenticatedSearchQuota() throws Exception {
        when(limiter.tryAcquire("ratelimit:search:user:reader", 60, 60)).thenReturn(false);
        mvc.perform(session("{\"task\":\"agenda\"}").with(csrf())).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(429));
        verifyNoInteractions(search);
    }
}
