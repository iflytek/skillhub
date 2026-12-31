package com.iflytek.skillhub.auth.policy;

import com.iflytek.skillhub.auth.token.ApiTokenScopes;
import java.util.List;
import java.util.Set;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;

/**
 * Authoritative route-policy catalog shared by web security configuration,
 * API-token scope checks, and request-context projection.
 */
@Component
public class RouteSecurityPolicyRegistry {
    public static final java.util.regex.Pattern DIRECTORY_SCIM_PATH = java.util.regex.Pattern.compile(
            "^/api/v1/organizations/([^/]+)/directory-connections/([^/]+)/scim/v2(?:/.*)?$");
    private static final String ENTERPRISE_CONFIRMATION_PREFIX = "/api/v1/auth/enterprise/confirmation/";
    private static final String SAML_PREFIX = "/api/v1/auth/enterprise/saml/";
    private static final String SAML_CONFIRMATION_PREFIX = SAML_PREFIX + "confirmations/";
    private static final java.util.regex.Pattern SAML_ACS = java.util.regex.Pattern.compile(
            SAML_PREFIX + "(?!confirmations/)[A-Za-z0-9][A-Za-z0-9_-]{7,127}/acs");
    private static final String GATEWAY_PREFIX = "/api/v1/auth/enterprise/gateway/";
    private static final java.util.regex.Pattern GATEWAY_CALLBACK = java.util.regex.Pattern.compile(
            GATEWAY_PREFIX + "(?!confirmations/)[A-Za-z0-9][A-Za-z0-9_-]{7,127}/callback");

    private static final List<RouteAuthorizationPolicy> AUTHORIZATION_POLICIES = List.of(
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/health"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/site-presentation"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/site-recommendations"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/site-recommendations/topics/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/site-presentation/assets/*"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/search"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/resolve/**"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/download/**"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/auth/providers"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/auth/methods"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/auth/me"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/auth/session/bootstrap"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/auth/direct/login"),
            RouteAuthorizationPolicy.permitAll(null, "/oauth2/authorization/**"),
            RouteAuthorizationPolicy.permitAll(null, "/login/oauth2/**"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/auth/local/**"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/auth/device/**"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/auth/enterprise/**"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/enterprise-setup/**"),
            RouteAuthorizationPolicy.roles(null, "/api/v1/organizations/*/directory-connections/*/scim/v2/**", "SCIM_DIRECTORY"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/organizations/*/cas-self-link/options"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/organizations/*/cas-self-link/*/prepare"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/organizations/*/saml-self-link/options"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/organizations/*/saml-self-link/*/prepare"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/organizations/*/saml-connections/*/trial"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/organizations/*/gateway-self-link/options"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/organizations/*/gateway-self-link/*/prepare"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/organizations/*/gateway-connections/*/trial"),
            RouteAuthorizationPolicy.permitAll(null, "/api/v1/check"),
            RouteAuthorizationPolicy.permitAll(null, "/actuator/health"),
            RouteAuthorizationPolicy.permitAll(null, "/v3/api-docs/**"),
            RouteAuthorizationPolicy.permitAll(null, "/swagger-ui/**"),
            RouteAuthorizationPolicy.permitAll(null, "/.well-known/**"),
            RouteAuthorizationPolicy.roles(null, "/actuator/prometheus", "SUPER_ADMIN", "AUDITOR"),
            RouteAuthorizationPolicy.roles(null, "/actuator/metrics", "SUPER_ADMIN"),
            RouteAuthorizationPolicy.roles(null, "/actuator/metrics/**", "SUPER_ADMIN"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/skills/*/star"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/skills/*/star"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/v1/skills/*/star"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/skills/*/rating"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/skills/*/rating"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/reviews"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/skills/*/reviews/me"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/skills/*/reviews/me"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/v1/skills/*/reviews/me"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/skills/*/star"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/skills/*/star"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/skills/*/star"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/skills/*/rating"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/skills/*/rating"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/reviews"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/skills/*/reviews/me"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/skills/*/reviews/me"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/skills/*/reviews/me"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/notifications"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/notifications/**"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/notifications/*/read"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/notifications/read-all"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/v1/notifications/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/reviews"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/reviews/**"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/reviews"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/reviews/*/approve"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/reviews/*/reject"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/reviews/*/withdraw"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/reviews/batch-preview"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/reviews/batch-decide"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/notifications"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/notifications/**"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/notifications/*/read"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/notifications/read-all"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/notifications/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/reviews"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/reviews/**"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/reviews"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/reviews/*/approve"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/reviews/*/reject"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/reviews/*/withdraw"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/reviews/batch-preview"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/reviews/batch-decide"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/skills/*/subscription"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/v1/skills/*/subscription"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/skills/*/subscription"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/skills/*/subscription"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/skills/discover"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/skills/avatar-uploads"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/skills/package-preview"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/skills/avatar-uploads/*/image"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/avatar"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/versions"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/versions/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/download"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/versions/*/download"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/versions/*/files"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/versions/*/file"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/resolve"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/tags"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/labels"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/tags/*/download"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/tags/*/files"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/skills/*/*/tags/*/file"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/labels"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/skills/avatar-uploads"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/skills/package-preview"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/skills/avatar-uploads/*/image"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/avatar"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/versions"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/versions/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/download"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/versions/*/download"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/versions/*/files"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/versions/*/file"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/resolve"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/tags"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/labels"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/tags/*/download"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/tags/*/files"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/skills/*/*/tags/*/file"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/labels"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/suites/*/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/suites/*/*/labels"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/suites/*/*/labels/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/v1/suites/*/*/labels/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/resources"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/me/suites"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/v1/suites/*/*/versions"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.POST, "/api/v1/suites/*/*/install-plan"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/suites/member-candidates"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/versions"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/suites/*/versions/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/versions/*/submit"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/versions/*/publish"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/versions/*/reopen"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/versions/*/yank"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/hide"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/restore"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/archive"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/*/unarchive"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/v1/suites/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/reviews/*/approve"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suites/reviews/*/reject"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suite-bundles/preview"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suite-bundles/previews/*/confirm"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/suite-bundles/operations/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suite-bundles/operations/*/cancel"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/v1/suite-bundles/operations/*/retry"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/suites/*/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/suites/*/*/labels"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/suites/*/*/labels/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/suites/*/*/labels/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/resources"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/github-repositories/*/install-plan"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/cli/v1/github-repositories/*/install-plan"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/github-repositories"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/github-repositories/*"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/github-repositories/*/snapshots/*/archive"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/me/suites"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/web/suites/*/*/versions"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.POST, "/api/web/suites/*/*/install-plan"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/suites/member-candidates"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/versions"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/suites/*/versions/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/versions/*/submit"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/versions/*/publish"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/versions/*/reopen"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/versions/*/yank"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/hide"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/restore"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/archive"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/*/unarchive"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/suites/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/reviews/*/approve"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suites/reviews/*/reject"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suite-bundles/preview"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suite-bundles/previews/*/confirm"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/suite-bundles/operations/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suite-bundles/operations/*/cancel"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/web/suite-bundles/operations/*/retry"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/v1/skills/id/*"),
            RouteAuthorizationPolicy.roles(HttpMethod.DELETE, "/api/v1/skills/*/*", "SUPER_ADMIN"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/skills/id/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/web/skills/*/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/namespaces"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/v1/namespaces/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/namespaces"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/web/namespaces/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/v1/namespaces/*/members/*/team-auto-publication"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.PUT, "/api/web/namespaces/*/members/*/team-auto-publication"),
            RouteAuthorizationPolicy.authenticated(null, "/api/v1/admin/**"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/cli/v1/auth/whoami"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.GET, "/api/cli/v1/namespaces/*/skills"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/cli/v1/skills/search"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/cli/v1/skills/*/*/resolve"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/cli/v1/skills/*/*/download"),
            RouteAuthorizationPolicy.permitAll(HttpMethod.GET, "/api/cli/v1/skills/*/*/versions/*/download"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.DELETE, "/api/cli/v1/skills/*/*"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/cli/v1/skills/*/publish"),
            RouteAuthorizationPolicy.authenticated(HttpMethod.POST, "/api/cli/v1/skills/*/publish/validate")
    );

    private static final List<ApiTokenPolicy> API_TOKEN_POLICIES = List.of(
            ApiTokenPolicy.allow(null, "/api/v1/health"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/site-presentation"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/site-recommendations"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/site-recommendations/topics/*"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/site-presentation/assets/*"),
            ApiTokenPolicy.allow(null, "/api/v1/auth/providers"),
            ApiTokenPolicy.allow(null, "/api/v1/auth/methods"),
            ApiTokenPolicy.allow(null, "/api/v1/auth/me"),
            ApiTokenPolicy.allow(null, "/api/v1/auth/device/**"),
            ApiTokenPolicy.allow(null, "/api/v1/check"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/whoami"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/search"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/skills"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/discover", ApiTokenScopes.READ),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/package-preview", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/package-preview", "skill:submit"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/skills/**"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/web/skills"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/web/skills/**"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/labels"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/web/labels"),
            ApiTokenPolicy.allow(HttpMethod.PUT, "/api/v1/skills/*/star"),
            ApiTokenPolicy.allow(HttpMethod.DELETE, "/api/v1/skills/*/star"),
            ApiTokenPolicy.allow(HttpMethod.PUT, "/api/v1/skills/*/rating"),
            ApiTokenPolicy.allow(HttpMethod.PUT, "/api/v1/skills/*/reviews/me"),
            ApiTokenPolicy.allow(HttpMethod.DELETE, "/api/v1/skills/*/reviews/me"),
            ApiTokenPolicy.allow(HttpMethod.PUT, "/api/web/skills/*/star"),
            ApiTokenPolicy.allow(HttpMethod.DELETE, "/api/web/skills/*/star"),
            ApiTokenPolicy.allow(HttpMethod.PUT, "/api/web/skills/*/rating"),
            ApiTokenPolicy.allow(HttpMethod.PUT, "/api/web/skills/*/reviews/me"),
            ApiTokenPolicy.allow(HttpMethod.DELETE, "/api/web/skills/*/reviews/me"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/notifications", ApiTokenScopes.NOTIFICATION_READ),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/notifications/**", ApiTokenScopes.NOTIFICATION_READ),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/v1/notifications/*/read", ApiTokenScopes.NOTIFICATION_MANAGE),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/v1/notifications/read-all", ApiTokenScopes.NOTIFICATION_MANAGE),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/notifications/*", ApiTokenScopes.NOTIFICATION_MANAGE),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/reviews", ApiTokenScopes.REVIEW_READ),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/reviews/**", ApiTokenScopes.REVIEW_READ),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/reviews", ApiTokenScopes.SUBMIT),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/reviews/*/approve", ApiTokenScopes.REVIEW_DECIDE),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/reviews/*/reject", ApiTokenScopes.REVIEW_DECIDE),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/reviews/*/withdraw", ApiTokenScopes.MANAGE),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/reviews/batch-preview", ApiTokenScopes.REVIEW_DECIDE),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/reviews/batch-decide", ApiTokenScopes.REVIEW_DECIDE),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/web/notifications", ApiTokenScopes.NOTIFICATION_READ),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/web/notifications/**", ApiTokenScopes.NOTIFICATION_READ),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/web/notifications/*/read", ApiTokenScopes.NOTIFICATION_MANAGE),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/web/notifications/read-all", ApiTokenScopes.NOTIFICATION_MANAGE),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/web/notifications/*", ApiTokenScopes.NOTIFICATION_MANAGE),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/web/reviews", ApiTokenScopes.REVIEW_READ),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/web/reviews/**", ApiTokenScopes.REVIEW_READ),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/reviews", ApiTokenScopes.SUBMIT),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/reviews/*/approve", ApiTokenScopes.REVIEW_DECIDE),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/reviews/*/reject", ApiTokenScopes.REVIEW_DECIDE),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/reviews/*/withdraw", ApiTokenScopes.MANAGE),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/reviews/batch-preview", ApiTokenScopes.REVIEW_DECIDE),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/reviews/batch-decide", ApiTokenScopes.REVIEW_DECIDE),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/me/skills", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/namespaces/*/members", "namespace:read"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/namespaces/*/member-candidates", "namespace:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/namespaces/*/members", "namespace:manage"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/namespaces/*/members/*", "namespace:manage"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/v1/namespaces/*/members/*/role", "namespace:manage"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/namespaces"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/namespaces/*"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/web/namespaces"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/web/namespaces/*"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/me/namespaces", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/me/namespaces/page", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/web/me/namespaces", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/web/me/namespaces/page", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/v1/skills/*/subscription", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/skills/*/subscription", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/web/skills/*/subscription", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/web/skills/*/subscription", "skill:read"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/suites/**"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/v1/suites/*/*/labels/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/suites/*/*/labels/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/v1/skills/*/*/labels/*", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/skills/*/*/labels/*", "skill:manage"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/resources"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/me/suites", "skill:read"),
            ApiTokenPolicy.allow(HttpMethod.POST, "/api/v1/suites/*/*/install-plan"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/versions", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/v1/suites/*/versions/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/versions/*/submit", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/versions/*/publish", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/versions/*/reopen", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/versions/*/yank", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/hide", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/restore", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/archive", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suites/*/unarchive", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/suites/*", "skill:delete"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suite-bundles/preview", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suite-bundles/previews/*/confirm", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/v1/suite-bundles/operations/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suite-bundles/operations/*/cancel", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/suite-bundles/operations/*/retry", "suite:legacy-write"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/web/suites/**"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/web/suites/*/*/labels/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/web/suites/*/*/labels/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/web/skills/*/*/labels/*", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/web/skills/*/*/labels/*", "skill:manage"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/web/resources"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/web/me/suites", "skill:read"),
            ApiTokenPolicy.allow(HttpMethod.POST, "/api/web/suites/*/*/install-plan"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/versions", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.PUT, "/api/web/suites/*/versions/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/versions/*/submit", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/versions/*/publish", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/versions/*/reopen", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/versions/*/yank", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/hide", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/restore", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/archive", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suites/*/unarchive", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/web/suites/*", "skill:delete"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suite-bundles/preview", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suite-bundles/previews/*/confirm", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/web/suite-bundles/operations/*", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suite-bundles/operations/*/cancel", "suite:legacy-write"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/suite-bundles/operations/*/retry", "suite:legacy-write"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/resolve/**"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/download"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/v1/download/**"),
            ApiTokenPolicy.allow(null, "/.well-known/**"),
            ApiTokenPolicy.allow(null, "/actuator/health"),
            ApiTokenPolicy.allow(null, "/v3/api-docs/**"),
            ApiTokenPolicy.allow(null, "/swagger-ui/**"),
            ApiTokenPolicy.require(null, "/api/v1/tokens", "token:manage"),
            ApiTokenPolicy.require(null, "/api/v1/tokens/**", "token:manage"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/skills/id/*", "skill:delete"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/skills/*/*", "skill:delete"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/v1/skills/*/*/versions/*", "skill:delete"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/web/skills/*/*/versions/*", "skill:delete"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/visibility", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/visibility", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/archive", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/unarchive", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/archive", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/unarchive", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/versions/*/withdraw-review", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/versions/*/withdraw-review", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/versions/*/rerelease", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/versions/*/rerelease", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/submit-review", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/submit-review", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/confirm-publish", "skill:publish-private"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/confirm-publish", "skill:publish-private"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/*/versions/*/yank", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/*/versions/*/yank", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/publish", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/skills/*/versions/*/security-audit/retry", "skill:manage"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/web/skills/*/publish", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/v1/publish", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/cli/v1/github-repositories/*/install-plan", "skill:read"),
            ApiTokenPolicy.require(HttpMethod.GET, "/api/web/github-repositories/*/install-plan", "skill:read"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/cli/v1/auth/whoami"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/cli/v1/namespaces/*/skills"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/cli/v1/skills/search"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/cli/v1/skills/*/*/resolve"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/cli/v1/skills/*/*/download"),
            ApiTokenPolicy.allow(HttpMethod.GET, "/api/cli/v1/skills/*/*/versions/*/download"),
            ApiTokenPolicy.require(HttpMethod.DELETE, "/api/cli/v1/skills/*/*", "skill:delete"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/cli/v1/skills/*/publish", "skill:submit"),
            ApiTokenPolicy.require(HttpMethod.POST, "/api/cli/v1/skills/*/publish/validate", "skill:submit")
    );

    /**
     * Authorization routes that intentionally have no API-token counterpart, keyed as
     * {@code "<METHOD|ANY> <pattern>"} to match {@link #routeKey(HttpMethod, String)}.
     *
     * <p>These are browser-session surfaces: the interactive login flows, the admin console,
     * the GitHub repository catalog, team-only automatic publication grants, skill deletion, and
     * custom-credential provisioning endpoints. Ordinary bearer tokens are deliberately rejected
     * on exactly these routes; custom credential filters own their authentication.</p>
     */
    private static final Set<String> SESSION_ONLY_ROUTES = Set.of(
            "ANY /api/v1/auth/session/bootstrap",
            "ANY /api/v1/auth/direct/login",
            "ANY /api/v1/auth/local/**",
            "ANY /api/v1/auth/enterprise/**",
            "ANY /api/v1/enterprise-setup/**",
            "ANY /api/v1/organizations/*/directory-connections/*/scim/v2/**",
            "GET /api/v1/organizations/*/cas-self-link/options",
            "POST /api/v1/organizations/*/cas-self-link/*/prepare",
            "GET /api/v1/organizations/*/saml-self-link/options",
            "POST /api/v1/organizations/*/saml-self-link/*/prepare",
            "POST /api/v1/organizations/*/saml-connections/*/trial",
            "GET /api/v1/organizations/*/gateway-self-link/options",
            "POST /api/v1/organizations/*/gateway-self-link/*/prepare",
            "POST /api/v1/organizations/*/gateway-connections/*/trial",
            "ANY /api/v1/admin/**",
            "GET /api/web/github-repositories",
            "GET /api/web/github-repositories/*",
            "GET /api/web/github-repositories/*/snapshots/*/archive",
            "POST /api/v1/skills/avatar-uploads",
            "POST /api/web/skills/avatar-uploads",
            "POST /api/v1/suites/reviews/*/approve",
            "POST /api/v1/suites/reviews/*/reject",
            "POST /api/web/suites/reviews/*/approve",
            "POST /api/web/suites/reviews/*/reject",
            "DELETE /api/web/skills/id/*",
            "DELETE /api/web/skills/*/*",
            "PUT /api/v1/namespaces/*/members/*/team-auto-publication",
            "PUT /api/web/namespaces/*/members/*/team-auto-publication"
    );

    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    public List<RouteAuthorizationPolicy> authorizationPolicies() {
        return AUTHORIZATION_POLICIES;
    }

    public List<ApiTokenPolicy> apiTokenPolicies() {
        return API_TOKEN_POLICIES;
    }

    /**
     * Resolves the first matching authorization policy for a request. Routes not
     * listed in the catalog follow Spring Security's authenticated fallback.
     */
    public AccessLevel accessLevel(String method, String path) {
        if (path == null) {
            return AccessLevel.AUTHENTICATED;
        }
        return AUTHORIZATION_POLICIES.stream()
                .filter(policy -> policy.matches(method, path, pathMatcher))
                .map(RouteAuthorizationPolicy::accessLevel)
                .findFirst()
                .orElse(AccessLevel.AUTHENTICATED);
    }

    /**
     * Authorization routes that are deliberately unreachable with an API token.
     */
    public Set<String> sessionOnlyRoutes() {
        return SESSION_ONLY_ROUTES;
    }

    /**
     * Stable key for a route in the authorization list, used to pair it with
     * {@link #sessionOnlyRoutes()}.
     */
    public static String routeKey(HttpMethod method, String pattern) {
        return (method == null ? "ANY" : method.name()) + " " + pattern;
    }

    /**
     * Returns the application-relative request path used by security policies.
     *
     * <p>When a reverse proxy supplies {@code X-Forwarded-Prefix}, Spring exposes
     * that external prefix through {@code getRequestURI()} while keeping the
     * application route in {@code getServletPath()}. Security filters must match
     * the latter or bearer authentication is skipped for sub-path deployments.</p>
     */
    public static String requestPath(HttpServletRequest request) {
        String servletPath = request.getServletPath();
        if (servletPath != null && !servletPath.isBlank()) {
            return servletPath;
        }
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && uri.startsWith(context + "/")) {
            return uri.substring(context.length());
        }
        return uri;
    }

    public static boolean isEnterpriseConfirmationPath(String path) {
        return path != null && (path.startsWith(ENTERPRISE_CONFIRMATION_PREFIX) || path.startsWith(SAML_CONFIRMATION_PREFIX)
                || path.startsWith(GATEWAY_PREFIX + "confirmations/"));
    }

    public static String diagnosticRequestTarget(HttpServletRequest request) {
        return isEnterpriseConfirmationPath(requestPath(request))
                ? ENTERPRISE_CONFIRMATION_PREFIX + "[redacted]" : request.getRequestURI();
    }

    public static boolean isDirectoryScimPath(String path) {
        return path != null && path.startsWith("/api/v1/organizations/") && DIRECTORY_SCIM_PATH.matcher(path).matches();
    }

    public ApiTokenAuthorizationDecision authorizeApiToken(String method, String path, Set<String> tokenScopes) {
        if (!isApiPath(path)) {
            return ApiTokenAuthorizationDecision.allow();
        }

        for (ApiTokenPolicy policy : API_TOKEN_POLICIES) {
            if (!policy.matches(method, path, pathMatcher)) {
                continue;
            }
            if (policy.requiredScope() == null || tokenScopes.contains(policy.requiredScope())) {
                return ApiTokenAuthorizationDecision.allow();
            }
            return ApiTokenAuthorizationDecision.missingScope(policy.requiredScope());
        }

        return ApiTokenAuthorizationDecision.unsupported(path);
    }

    public boolean shouldIgnoreCsrf(String method, String path, String authorizationHeader) {
        return shouldIgnoreCsrf(method, path, authorizationHeader, false);
    }

    public boolean shouldIgnoreCsrf(String method, String path, String authorizationHeader, boolean hasSessionCookie) {
        if (path != null && path.startsWith(GATEWAY_PREFIX)) {
            return "POST".equals(method) && GATEWAY_CALLBACK.matcher(path).matches();
        }
        if (path != null && path.startsWith(SAML_PREFIX)) {
            return "POST".equals(method) && SAML_ACS.matcher(path).matches();
        }
        // Enterprise credential and confirmation actions use browser CSRF protection.
        if (path != null && (isEnterpriseConfirmationPath(path)
                || path.startsWith("/api/v1/auth/enterprise/ldap/")
                || (path.startsWith("/api/v1/organizations/")
                        && (path.contains("/ldap-link/") || path.contains("/cas-self-link/")
                            || path.contains("/gateway-self-link/") || path.contains("/gateway-connections/")
                            || path.contains("/saml-self-link/") || path.contains("/saml-connections/"))))) {
            return false;
        }
        if (!hasSessionCookie && authorizationHeader != null && authorizationHeader.startsWith("Bearer ")) {
            return true;
        }
        if (path == null) {
            return false;
        }
        if (!"POST".equalsIgnoreCase(method)) {
            return false;
        }
        return "/api/v1/auth/device/code".equals(path)
                || (!hasSessionCookie && "/api/v1/skills/discover".equals(path))
                || "/api/v1/auth/device/token".equals(path)
                || "/api/v1/auth/enterprise/discovery".equals(path);
    }

    public boolean shouldProjectRequestContext(String path) {
        return path != null && path.startsWith("/api/");
    }

    private boolean isApiPath(String path) {
        return shouldProjectRequestContext(path);
    }

    public record ApiTokenAuthorizationDecision(boolean allowed, String requiredScope, String message) {
        public static ApiTokenAuthorizationDecision allow() {
            return new ApiTokenAuthorizationDecision(true, null, null);
        }

        public static ApiTokenAuthorizationDecision missingScope(String requiredScope) {
            return new ApiTokenAuthorizationDecision(false, requiredScope, "Missing API token scope: " + requiredScope);
        }

        public static ApiTokenAuthorizationDecision unsupported(String path) {
            return new ApiTokenAuthorizationDecision(false, null, "API token cannot access endpoint: " + path);
        }
    }

    public enum AccessLevel {
        PERMIT_ALL,
        AUTHENTICATED,
        ROLE_PROTECTED
    }

    public record RouteAuthorizationPolicy(HttpMethod method, String pattern, AccessLevel accessLevel, String[] roles) {
        public static RouteAuthorizationPolicy permitAll(HttpMethod method, String pattern) {
            return new RouteAuthorizationPolicy(method, pattern, AccessLevel.PERMIT_ALL, new String[0]);
        }

        public static RouteAuthorizationPolicy authenticated(HttpMethod method, String pattern) {
            return new RouteAuthorizationPolicy(method, pattern, AccessLevel.AUTHENTICATED, new String[0]);
        }

        public static RouteAuthorizationPolicy roles(HttpMethod method, String pattern, String... roles) {
            return new RouteAuthorizationPolicy(method, pattern, AccessLevel.ROLE_PROTECTED, roles);
        }

        public RequestMatcher toRequestMatcher() {
            return method == null
                    ? PathPatternRequestMatcher.pathPattern(pattern)
                    : PathPatternRequestMatcher.pathPattern(method, pattern);
        }

        boolean matches(String requestMethod, String requestPath, AntPathMatcher matcher) {
            if (method != null && (requestMethod == null || !method.name().equalsIgnoreCase(requestMethod))) {
                return false;
            }
            return matcher.match(pattern, requestPath);
        }
    }

    public record ApiTokenPolicy(HttpMethod method, String pattern, String requiredScope) {
        static ApiTokenPolicy allow(HttpMethod method, String pattern) {
            return new ApiTokenPolicy(method, pattern, null);
        }

        static ApiTokenPolicy require(HttpMethod method, String pattern, String requiredScope) {
            return new ApiTokenPolicy(method, pattern, requiredScope);
        }

        boolean matches(String requestMethod, String requestPath, AntPathMatcher matcher) {
            if (method != null && (requestMethod == null || !method.name().equalsIgnoreCase(requestMethod))) {
                return false;
            }
            return matcher.match(pattern, requestPath);
        }
    }
}
