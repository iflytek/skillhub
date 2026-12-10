package com.iflytek.skillhub.compat;

import com.iflytek.skillhub.auth.token.ApiTokenAuthenticationFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;

/**
 * Declares a dedicated stateless security chain for public compatibility endpoints used by
 * registry-style clients.
 */
@Configuration
public class ClawHubRegistrySecurityConfig {

    @Bean
    @Order(0)
    public SecurityFilterChain publicLabelFilterChain(HttpSecurity http) throws Exception {
        http
                .securityMatcher(
                        new OrRequestMatcher(
                                new AntPathRequestMatcher("/api/v1/labels", HttpMethod.GET.name()),
                                new AntPathRequestMatcher("/api/web/labels", HttpMethod.GET.name())
                        )
                )
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .requestCache(cache -> cache.disable())
                .securityContext(context -> context.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));

        return http.build();
    }

    @Bean
    @Order(1)
    public SecurityFilterChain clawHubRegistryFilterChain(
            HttpSecurity http,
            ApiTokenAuthenticationFilter apiTokenAuthenticationFilter) throws Exception {
        http
                .securityMatcher(new AndRequestMatcher(
                        new OrRequestMatcher(
                                new AntPathRequestMatcher("/api/v1/search"),
                                new AntPathRequestMatcher("/api/v1/download"),
                                new AntPathRequestMatcher("/api/v1/skills/*")),
                        new NegatedRequestMatcher(new OrRequestMatcher(
                                new AntPathRequestMatcher("/api/v1/skills/discover", HttpMethod.POST.name()),
                                new AntPathRequestMatcher("/api/v1/skills/package-preview", HttpMethod.POST.name()),
                                new AntPathRequestMatcher("/api/v1/skills/avatar-uploads", HttpMethod.POST.name())))
                ))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(apiTokenAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
