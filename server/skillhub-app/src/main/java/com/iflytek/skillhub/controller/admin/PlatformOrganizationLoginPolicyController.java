package com.iflytek.skillhub.controller.admin;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.OrganizationLoginPolicyBreakGlassRequest;
import com.iflytek.skillhub.dto.OrganizationLoginPolicyResponse;
import com.iflytek.skillhub.ratelimit.RateLimit;
import com.iflytek.skillhub.service.OrganizationLoginPolicyAppService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/organizations/{organizationId}/login-policy")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class PlatformOrganizationLoginPolicyController extends BaseApiController {
    private final OrganizationLoginPolicyAppService policy;

    public PlatformOrganizationLoginPolicyController(ApiResponseFactory responses,
                                                     OrganizationLoginPolicyAppService policy) {
        super(responses);
        this.policy = policy;
    }

    @PostMapping("/suspend")
    @RateLimit(category = "platform-login-policy-break-glass", authenticated = 5, windowSeconds = 60)
    @Operation(operationId = "emergencySuspendOrganizationLoginPolicy",
            summary = "Emergency suspend an organization's enforced enterprise login policy")
    public ApiResponse<OrganizationLoginPolicyResponse> suspend(
            @PathVariable String organizationId,
            @Valid @RequestBody OrganizationLoginPolicyBreakGlassRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated",
                policy.breakGlassSuspend(organizationId, principal.userId(), request.reason()));
    }

    @PostMapping("/restore")
    @RateLimit(category = "platform-login-policy-break-glass", authenticated = 5, windowSeconds = 60)
    @Operation(operationId = "restoreOrganizationLoginPolicy",
            summary = "Emergency restore optional login access for an organization")
    public ApiResponse<OrganizationLoginPolicyResponse> restore(
            @PathVariable String organizationId,
            @Valid @RequestBody OrganizationLoginPolicyBreakGlassRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated",
                policy.breakGlassRestore(organizationId, principal.userId(), request.reason()));
    }
}
