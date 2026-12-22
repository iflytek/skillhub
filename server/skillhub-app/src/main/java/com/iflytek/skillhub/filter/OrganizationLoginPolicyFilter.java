package com.iflytek.skillhub.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.policy.OrganizationLoginPolicy;
import com.iflytek.skillhub.auth.policy.OrganizationLoginPolicyRepository;
import com.iflytek.skillhub.auth.policy.OrganizationLoginPolicyState;
import com.iflytek.skillhub.auth.policy.RouteSecurityPolicyRegistry;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Rejects interactive organization API access until the session carries the required enterprise origin. */
@Component
@Order(SecurityFilterProperties.DEFAULT_FILTER_ORDER + 2)
public class OrganizationLoginPolicyFilter extends OncePerRequestFilter {

    private static final Pattern ORGANIZATION_PATH =
            Pattern.compile("^/api/v1/organizations/([^/]+)(?:/|$)");
    private static final Pattern NAMESPACE_PATH =
            Pattern.compile("^/(?:api/v1|api/web)/namespaces/([^/]+)(?:/|$)");
    private static final Pattern NAMESPACE_RESOURCE_PATH =
            Pattern.compile("^/(?:api/v1|api/web)/(?:skills|suites)/([^/]+)(?:/|$)");

    private final OrganizationLoginPolicyRepository policies;
    private final OrganizationRepository organizations;
    private final NamedParameterJdbcTemplate jdbc;
    private final ApiResponseFactory apiResponseFactory;
    private final ObjectMapper objectMapper;

    public OrganizationLoginPolicyFilter(OrganizationLoginPolicyRepository policies,
                                         OrganizationRepository organizations,
                                         NamedParameterJdbcTemplate jdbc,
                                         ApiResponseFactory apiResponseFactory,
                                         ObjectMapper objectMapper) {
        this.policies = policies;
        this.organizations = organizations;
        this.jdbc = jdbc;
        this.apiResponseFactory = apiResponseFactory;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = RouteSecurityPolicyRegistry.requestPath(request);
        if (path == null) {
            filterChain.doFilter(request, response);
            return;
        }
        Matcher matcher = ORGANIZATION_PATH.matcher(path);
        PlatformPrincipal principal = resolvePrincipal(request);
        if (principal == null || "api_token".equals(principal.oauthProvider())) {
            filterChain.doFilter(request, response);
            return;
        }
        if (!matcher.find()) {
            Matcher namespaceMatcher = NAMESPACE_PATH.matcher(path);
            if (namespaceMatcher.find()) {
                enforceNamespace(namespaceMatcher.group(1), true, principal, request, response, filterChain);
                return;
            }
            Matcher resourceMatcher = NAMESPACE_RESOURCE_PATH.matcher(path);
            if (resourceMatcher.find()) {
                enforceNamespace(resourceMatcher.group(1), false, principal, request, response, filterChain);
                return;
            }
            filterChain.doFilter(request, response);
            return;
        }
        String organizationId = matcher.group(1);
        OrganizationLoginPolicy policy = policies.findById(organizationId).orElse(null);
        if (policy == null || policy.getState() != OrganizationLoginPolicyState.REQUIRED) {
            filterChain.doFilter(request, response);
            return;
        }
        HttpSession session = request.getSession(false);
        String sessionOrganizationId = session == null ? null
                : text(session.getAttribute("enterprise.organizationId"));
        String provider = principal.oauthProvider();
        if (organizationId.equals(sessionOrganizationId)
                && provider != null && provider.startsWith("enterprise-")) {
            filterChain.doFilter(request, response);
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("organizationId", organizationId);
        organizations.findById(organizationId).ifPresent(organization ->
                data.put("organizationSlug", organization.getSlug()));
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(),
                apiResponseFactory.errorWithData(HttpServletResponse.SC_FORBIDDEN,
                        "error.auth.organization.enterpriseLoginRequired", data));
    }

    private void enforceNamespace(String namespaceReference, boolean allowNumericId, PlatformPrincipal principal,
                                  HttpServletRequest request, HttpServletResponse response,
                                  FilterChain filterChain) throws IOException, ServletException {
        List<Map<String, Object>> required = jdbc.queryForList("""
                SELECT p.organization_id AS organization_id, o.slug AS organization_slug
                FROM organization_login_policy p
                JOIN organization o ON o.id = p.organization_id AND o.status = 'ACTIVE'
                JOIN organization_membership m ON m.organization_id = p.organization_id
                     AND m.user_id = :userId AND m.status = 'ACTIVE'
                JOIN organization_namespace_entitlement_mapping map
                     ON map.organization_id = p.organization_id AND map.status = 'ACTIVE'
                JOIN namespace n ON n.id = map.namespace_id
                WHERE p.state = 'REQUIRED'
                  AND (n.slug = :namespaceReference
                       OR (:allowNumericId AND CAST(n.id AS VARCHAR) = :namespaceReference))
                ORDER BY p.organization_id
                """, new MapSqlParameterSource("userId", principal.userId())
                .addValue("namespaceReference", namespaceReference)
                .addValue("allowNumericId", allowNumericId));
        if (required.isEmpty()) {
            filterChain.doFilter(request, response);
            return;
        }
        HttpSession session = request.getSession(false);
        String sessionOrganizationId = session == null ? null
                : text(session.getAttribute("enterprise.organizationId"));
        String provider = principal.oauthProvider();
        boolean allowed = required.stream().anyMatch(row ->
                String.valueOf(row.get("organization_id")).equals(sessionOrganizationId))
                && provider != null && provider.startsWith("enterprise-");
        if (allowed) {
            filterChain.doFilter(request, response);
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("organizationId", required.getFirst().get("organization_id"));
        data.put("organizationSlug", required.getFirst().get("organization_slug"));
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(),
                apiResponseFactory.errorWithData(HttpServletResponse.SC_FORBIDDEN,
                        "error.auth.organization.enterpriseLoginRequired", data));
    }

    private PlatformPrincipal resolvePrincipal(HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof PlatformPrincipal principal) {
            return principal;
        }
        HttpSession session = request.getSession(false);
        Object sessionPrincipal = session == null ? null : session.getAttribute("platformPrincipal");
        return sessionPrincipal instanceof PlatformPrincipal principal ? principal : null;
    }

    private static String text(Object value) {
        return value instanceof String string && !string.isBlank() ? string : null;
    }
}
