package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.OrganizationLoginPolicyResponse;
import com.iflytek.skillhub.dto.OrganizationLoginPolicyUpdateRequest;
import com.iflytek.skillhub.ratelimit.RateLimit;
import com.iflytek.skillhub.service.OrganizationLoginPolicyAppService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations/{organizationId}/login-policy")
@PreAuthorize("isAuthenticated()")
public class OrganizationLoginPolicyController extends BaseApiController {
    private final OrganizationLoginPolicyAppService policy;

    public OrganizationLoginPolicyController(ApiResponseFactory responses,
                                             OrganizationLoginPolicyAppService policy) {
        super(responses);
        this.policy = policy;
    }

    @GetMapping
    @Operation(operationId = "getOrganizationLoginPolicy", summary = "Read the organization enterprise login policy")
    public ApiResponse<OrganizationLoginPolicyResponse> get(@PathVariable String organizationId,
                                                           @AuthenticationPrincipal PlatformPrincipal principal,
                                                           HttpServletRequest httpRequest) {
        HttpSession session = httpRequest.getSession(false);
        String sessionOrganizationId = session == null ? null
                : text(session.getAttribute("enterprise.organizationId"));
        return ok("response.success.read", policy.get(organizationId, principal.userId(),
                sessionOrganizationId, principal.oauthProvider()));
    }

    @PutMapping
    @RateLimit(category = "organization-login-policy-update", authenticated = 10, windowSeconds = 60)
    @Operation(operationId = "updateOrganizationLoginPolicy", summary = "Enable or disable enforced enterprise login")
    public ApiResponse<OrganizationLoginPolicyResponse> update(
            @PathVariable String organizationId,
            @Valid @RequestBody OrganizationLoginPolicyUpdateRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest httpRequest
    ) {
        HttpSession session = httpRequest.getSession(false);
        String sessionOrganizationId = session == null ? null
                : text(session.getAttribute("enterprise.organizationId"));
        OrganizationLoginPolicyResponse response = Boolean.TRUE.equals(request.enabled())
                ? policy.enable(organizationId, principal.userId(), request.expectedVersion(),
                sessionOrganizationId, principal.oauthProvider())
                : policy.disable(organizationId, principal.userId(), request.expectedVersion(),
                sessionOrganizationId, principal.oauthProvider());
        return ok("response.success.updated", response);
    }

    private static String text(Object value) {
        return value instanceof String string && !string.isBlank() ? string : null;
    }
}
