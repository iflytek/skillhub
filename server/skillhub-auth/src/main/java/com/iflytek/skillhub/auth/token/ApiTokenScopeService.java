package com.iflytek.skillhub.auth.token;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.policy.RouteSecurityPolicyRegistry;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Parses token scopes and evaluates whether a token may access a given HTTP
 * method and path combination.
 */
@Service
public class ApiTokenScopeService {

    public static final String PROFILE_DEFAULT = "default";
    public static final String PROFILE_READONLY = "readonly";
    public static final String PROFILE_CANDIDATE = "candidate";
    public static final String PROFILE_PRIVATE = "private";
    public static final String PROFILE_FULL = "full";
    public static final String PROFILE_CUSTOM = "custom";

    private static final Set<String> DEFAULT_PROFILE_SCOPES = Set.of(
            ApiTokenScopes.READ, ApiTokenScopes.LEGACY_PUBLISH,
            ApiTokenScopes.DELETE, "namespace:manage");
    private static final Set<String> READONLY_PROFILE_SCOPES = Set.of(ApiTokenScopes.READ);
    private static final Set<String> CANDIDATE_PROFILE_SCOPES = Set.of(
            ApiTokenScopes.READ, ApiTokenScopes.SUBMIT);
    private static final Set<String> PRIVATE_PROFILE_SCOPES = Set.of(
            ApiTokenScopes.READ, ApiTokenScopes.SUBMIT, ApiTokenScopes.PUBLISH_PRIVATE);
    private static final Set<String> FULL_PROFILE_SCOPES = Set.of(
            ApiTokenScopes.READ, ApiTokenScopes.SUBMIT, ApiTokenScopes.PUBLISH_PRIVATE,
            ApiTokenScopes.LEGACY_PUBLISH, ApiTokenScopes.MANAGE, "namespace:read",
            "namespace:manage", ApiTokenScopes.DELETE, ApiTokenScopes.TOKEN_MANAGE,
            ApiTokenScopes.NOTIFICATION_READ, ApiTokenScopes.NOTIFICATION_MANAGE,
            ApiTokenScopes.REVIEW_READ, ApiTokenScopes.REVIEW_DECIDE);

    private static final Set<String> ISSUABLE_SCOPES = Set.of(
            ApiTokenScopes.READ, ApiTokenScopes.SUBMIT, ApiTokenScopes.PUBLISH_PRIVATE,
            ApiTokenScopes.MANAGE, ApiTokenScopes.DELETE, ApiTokenScopes.TOKEN_MANAGE,
            ApiTokenScopes.LEGACY_PUBLISH, ApiTokenScopes.NOTIFICATION_READ,
            ApiTokenScopes.NOTIFICATION_MANAGE, ApiTokenScopes.REVIEW_READ,
            ApiTokenScopes.REVIEW_DECIDE, "namespace:read", "namespace:manage");

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final RouteSecurityPolicyRegistry routeSecurityPolicyRegistry;

    public ApiTokenScopeService(ObjectMapper objectMapper,
                                RouteSecurityPolicyRegistry routeSecurityPolicyRegistry) {
        this.objectMapper = objectMapper;
        this.routeSecurityPolicyRegistry = routeSecurityPolicyRegistry;
    }

    public Set<String> issuedScopes(com.iflytek.skillhub.auth.entity.ApiToken token) {
        Set<String> scopes = parseScopes(token.getScopeJson());
        if (token.isNamespaceScopesIssued()) return scopes;
        Set<String> original = new LinkedHashSet<>(scopes);
        original.removeAll(Set.of("namespace:read", "namespace:manage"));
        return Set.copyOf(original);
    }

    public Set<String> parseScopes(String scopeJson) {
        if (scopeJson == null || scopeJson.isBlank()) {
            return Set.of();
        }

        try {
            List<String> scopes = objectMapper.readValue(scopeJson, STRING_LIST);
            Set<String> normalized = new LinkedHashSet<>();
            for (String scope : scopes) {
                if (scope != null) {
                    String trimmed = scope.trim();
                    if (!trimmed.isEmpty()) {
                        normalized.add(trimmed);
                    }
                }
            }
            return Set.copyOf(normalized);
        } catch (Exception e) {
            return Set.of();
        }
    }

    /** Expands stored legacy scopes without changing their persisted representation. */
    public Set<String> expandScopes(Set<String> scopes) {
        Set<String> capabilities = new LinkedHashSet<>(scopes);
        if (capabilities.remove(ApiTokenScopes.LEGACY_PUBLISH)) {
            capabilities.addAll(Set.of(ApiTokenScopes.SUBMIT, ApiTokenScopes.PUBLISH_PRIVATE,
                    ApiTokenScopes.MANAGE, ApiTokenScopes.SUITE_LEGACY_WRITE));
        }
        if (capabilities.contains("namespace:manage")) capabilities.add("namespace:read");
        return Set.copyOf(capabilities);
    }

    public Set<String> effectiveCapabilities(String scopeJson) {
        return expandScopes(parseScopes(scopeJson));
    }

    /**
     * Identifies a user-facing preset from the persisted, pre-expansion scopes.
     * Internal compatibility capabilities are deliberately excluded from the UI
     * capability catalog and remain represented by the legacy publish alias.
     */
    public String profile(String scopeJson) {
        return profile(parseScopes(scopeJson));
    }

    /**
     * Identifies a profile using the capabilities that are actually issued to
     * the token, preserving the restricted semantics of pre-migration tokens.
     */
    public String profile(com.iflytek.skillhub.auth.entity.ApiToken token) {
        return profile(issuedScopes(token));
    }

    private String profile(Set<String> scopes) {
        if (scopes.equals(DEFAULT_PROFILE_SCOPES)) return PROFILE_DEFAULT;
        if (scopes.equals(READONLY_PROFILE_SCOPES)) return PROFILE_READONLY;
        if (scopes.equals(CANDIDATE_PROFILE_SCOPES)) return PROFILE_CANDIDATE;
        if (scopes.equals(PRIVATE_PROFILE_SCOPES)) return PROFILE_PRIVATE;
        if (scopes.equals(FULL_PROFILE_SCOPES)) return PROFILE_FULL;
        return PROFILE_CUSTOM;
    }

    /** Issuance is strict; the internal Suite marker is never directly issuable. */
    public void validateScopes(List<String> scopes) {
        for (String scope : scopes) {
            if (scope == null || !ISSUABLE_SCOPES.contains(scope)) {
                throw new DomainBadRequestException("error.apiToken.scope.unknown", scope);
            }
        }
    }

    public Set<String> validateScopeJson(String scopeJson) {
        List<String> scopes;
        try {
            scopes = objectMapper.readValue(scopeJson, STRING_LIST);
        } catch (Exception exception) {
            throw new DomainBadRequestException("error.apiToken.scope.unknown", "invalid scope list");
        }
        if (scopes == null) {
            throw new DomainBadRequestException("error.apiToken.scope.unknown", "null");
        }
        validateScopes(scopes);
        return expandScopes(Set.copyOf(scopes));
    }

    public AuthorizationDecision authorize(String method, String path, Set<String> tokenScopes) {
        RouteSecurityPolicyRegistry.ApiTokenAuthorizationDecision decision =
                routeSecurityPolicyRegistry.authorizeApiToken(method, path, expandScopes(tokenScopes));
        if (decision.allowed()) {
            return AuthorizationDecision.allow();
        }
        if (decision.requiredScope() != null) {
            return AuthorizationDecision.missingScope(decision.requiredScope());
        }
        return AuthorizationDecision.unsupported(path);
    }

    public record AuthorizationDecision(boolean allowed, String requiredScope, String message) {
        public static AuthorizationDecision allow() {
            return new AuthorizationDecision(true, null, null);
        }

        public static AuthorizationDecision missingScope(String requiredScope) {
            return new AuthorizationDecision(false, requiredScope, "Missing API token scope: " + requiredScope);
        }

        public static AuthorizationDecision unsupported(String path) {
            return new AuthorizationDecision(false, null, "API token cannot access endpoint: " + path);
        }
    }
}
