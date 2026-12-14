package com.iflytek.skillhub.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.policy.RouteSecurityPolicyRegistry;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.auth.session.IdentitySessionOriginGuard;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Map;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Projects the authenticated principal into request attributes consumed by the controller layer.
 */
@Component
@Order(SecurityFilterProperties.DEFAULT_FILTER_ORDER + 1)
public class AuthContextFilter extends OncePerRequestFilter {

    private final NamespaceAccessService namespaceAccessService;
    private final UserAccountRepository userAccountRepository;
    private final ApiResponseFactory apiResponseFactory;
    private final ObjectMapper objectMapper;
    private final boolean enforceActiveUserCheck;
    private final RouteSecurityPolicyRegistry routeSecurityPolicyRegistry;
    private final IdentitySessionOriginGuard identitySessionOriginGuard;

    public AuthContextFilter(NamespaceAccessService namespaceAccessService,
                             UserAccountRepository userAccountRepository,
                             ApiResponseFactory apiResponseFactory,
                             ObjectMapper objectMapper,
                             @Value("${skillhub.auth.enforce-active-user-check:true}") boolean enforceActiveUserCheck,
                             RouteSecurityPolicyRegistry routeSecurityPolicyRegistry,
                             IdentitySessionOriginGuard identitySessionOriginGuard) {
        this.namespaceAccessService = namespaceAccessService;
        this.userAccountRepository = userAccountRepository;
        this.apiResponseFactory = apiResponseFactory;
        this.objectMapper = objectMapper;
        this.enforceActiveUserCheck = enforceActiveUserCheck;
        this.routeSecurityPolicyRegistry = routeSecurityPolicyRegistry;
        this.identitySessionOriginGuard = identitySessionOriginGuard;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String requestPath = RouteSecurityPolicyRegistry.requestPath(request);
        // A coexisting browser session must not supply a user or roles to a directory client.
        if (RouteSecurityPolicyRegistry.isDirectoryScimPath(requestPath)) {
            filterChain.doFilter(request, response);
            return;
        }
        boolean projectContext = routeSecurityPolicyRegistry.shouldProjectRequestContext(requestPath);
        boolean protectedManagement = requestPath != null && requestPath.startsWith("/actuator/")
                && routeSecurityPolicyRegistry.accessLevel(request.getMethod(), requestPath)
                        != RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL;
        if (!projectContext && !protectedManagement) {
            filterChain.doFilter(request, response);
            return;
        }
        PlatformPrincipal principal = resolvePrincipal(request);
        if (principal != null) {
            if (!identitySessionOriginGuard.isAllowed(request.getSession(false), principal)) {
                clearAuthentication(request);
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                objectMapper.writeValue(response.getOutputStream(),
                        apiResponseFactory.error(HttpServletResponse.SC_UNAUTHORIZED, "error.auth.enterprise.sessionRevoked"));
                return;
            }
            if (isInactiveUser(principal.userId())) {
                clearAuthentication(request);
                if (isAnonymousFallbackAllowed(request, requestPath)) {
                    filterChain.doFilter(request, response);
                    return;
                }
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                objectMapper.writeValue(
                        response.getOutputStream(),
                        apiResponseFactory.error(HttpServletResponse.SC_UNAUTHORIZED, "error.auth.local.accountDisabled")
                );
                return;
            }
            if (!projectContext) {
                filterChain.doFilter(request, response);
                return;
            }
            request.setAttribute("userId", principal.userId());
            request.setAttribute("platformRoles", principal.platformRoles() != null ? principal.platformRoles() : java.util.Set.of());
            Map<Long, NamespaceRole> userNsRoles =
                    namespaceAccessService.rolesForUser(principal.userId());
            request.setAttribute("userNsRoles", userNsRoles);
        }

        filterChain.doFilter(request, response);
    }

    private boolean isInactiveUser(String userId) {
        if (!enforceActiveUserCheck) {
            return false;
        }
        return userAccountRepository.findById(userId)
                .map(user -> !user.isActive())
                .orElse(true);
    }

    private void clearAuthentication(HttpServletRequest request) {
        SecurityContextHolder.clearContext();
        HttpSession session = request.getSession(false);
        if (session == null) {
            return;
        }
        session.removeAttribute("platformPrincipal");
        session.removeAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
    }

    private boolean isAnonymousFallbackAllowed(HttpServletRequest request, String requestPath) {
        return !"/api/v1/auth/me".equals(requestPath)
                && routeSecurityPolicyRegistry.accessLevel(request.getMethod(), requestPath)
                == RouteSecurityPolicyRegistry.AccessLevel.PERMIT_ALL;
    }

    private PlatformPrincipal resolvePrincipal(HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null) {
            Object principal = authentication.getPrincipal();
            if (principal instanceof PlatformPrincipal platformPrincipal) {
                return platformPrincipal;
            }
        }

        Object sessionPrincipal = request.getSession(false) != null
                ? request.getSession(false).getAttribute("platformPrincipal")
                : null;
        if (sessionPrincipal instanceof PlatformPrincipal platformPrincipal) {
            return platformPrincipal;
        }
        return null;
    }
}
