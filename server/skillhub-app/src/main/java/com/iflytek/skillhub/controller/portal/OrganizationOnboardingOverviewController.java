package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.OrganizationOnboardingOverviewResponse;
import com.iflytek.skillhub.service.OrganizationOnboardingOverviewAppService;
import io.swagger.v3.oas.annotations.Operation;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations/{organizationId}/onboarding-overview")
@PreAuthorize("isAuthenticated()")
public class OrganizationOnboardingOverviewController extends BaseApiController {
    private final OrganizationOnboardingOverviewAppService overview;

    public OrganizationOnboardingOverviewController(
            OrganizationOnboardingOverviewAppService overview, ApiResponseFactory responses
    ) {
        super(responses);
        this.overview = overview;
    }

    @GetMapping
    @Operation(operationId = "getOrganizationOnboardingOverview", summary = "Read the organization onboarding overview")
    public ApiResponse<OrganizationOnboardingOverviewResponse> getOrganizationOnboardingOverview(
            @PathVariable String organizationId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> namespaceRoles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read", overview.get(
                organizationId, principal.userId(), namespaceRoles == null ? Map.of() : namespaceRoles,
                principal.platformRoles()));
    }
}
