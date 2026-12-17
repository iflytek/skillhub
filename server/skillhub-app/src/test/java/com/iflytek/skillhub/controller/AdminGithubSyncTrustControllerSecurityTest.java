package com.iflytek.skillhub.controller;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.service.GithubSyncTrustAppService;
import com.iflytek.skillhub.support.PostgresTestImage;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The trust grant/revoke endpoint is {@code SUPER_ADMIN}-only and session/CSRF-protected. Ordinary
 * users and anonymous callers are rejected by the filter chain before the app service is reached.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
@TestPropertySource(properties = "skillhub.builtin-skills.enabled=false")
class AdminGithubSyncTrustControllerSecurityTest {

    private static final String TRUST = "/api/v1/admin/github-sync/sources/7/trust";

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PostgresTestImage.name());

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired private MockMvc mockMvc;
    @MockitoBean private GithubSyncTrustAppService trust;

    @Test
    void anonymousAndOrdinaryUserCannotGrantOrReadTrust() throws Exception {
        mockMvc.perform(get(TRUST)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(TRUST).with(authentication(auth("ordinary", "USER"))))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(TRUST).with(authentication(auth("ordinary", "USER"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"granted\":true,\"reason\":\"r\"}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(trust);
    }

    @Test
    void superAdminGrantsAndReadsTrustThroughSecurityChain() throws Exception {
        var response = new com.iflytek.skillhub.dto.GithubSyncTrustResponse(
                7, false, null, null, null, null, Map.of());
        when(trust.get(7)).thenReturn(response);
        when(trust.update(eq(7L), eq(true), eq("trusted upstream"), anyString(), any()))
                .thenReturn(response);

        mockMvc.perform(get(TRUST).with(authentication(auth("admin", "SUPER_ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.trusted").value(false));
        mockMvc.perform(put(TRUST).with(authentication(auth("admin", "SUPER_ADMIN"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"granted\":true,\"reason\":\"trusted upstream\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sourceId").value(7));
        verify(trust).update(eq(7L), eq(true), eq("trusted upstream"), anyString(), any());
    }

    @Test
    void superAdminWithoutCsrfIsRejected() throws Exception {
        mockMvc.perform(put(TRUST).with(authentication(auth("admin", "SUPER_ADMIN")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"granted\":true,\"reason\":\"trusted upstream\"}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(trust);
    }

    @Test
    void apiTokenWithSuperAdminRoleIsRejectedByScopeFilter() throws Exception {
        var principal = new PlatformPrincipal("token", "token", null, null, "api_token",
                Set.of("SUPER_ADMIN"), Set.of("skill:manage", "skill:submit", "skill:read"));
        var tokenAuth = new UsernamePasswordAuthenticationToken(principal, null,
                List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"),
                        new SimpleGrantedAuthority("SCOPE_skill:manage"),
                        new SimpleGrantedAuthority("SCOPE_skill:submit"),
                        new SimpleGrantedAuthority("SCOPE_skill:read")));

        mockMvc.perform(get(TRUST).with(authentication(tokenAuth)))
                .andExpect(status().isForbidden());
        verifyNoInteractions(trust);
    }

    private UsernamePasswordAuthenticationToken auth(String userId, String role) {
        var principal = new PlatformPrincipal(userId, userId, null, null, null, Set.of(role));
        return new UsernamePasswordAuthenticationToken(principal, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }
}
