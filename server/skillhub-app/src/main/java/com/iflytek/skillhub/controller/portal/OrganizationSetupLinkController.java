package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.OrganizationSetupLinkCreateRequest;
import com.iflytek.skillhub.dto.OrganizationSetupLinkResponse;
import com.iflytek.skillhub.ratelimit.RateLimit;
import com.iflytek.skillhub.service.OrganizationSetupLinkAppService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations/{organizationId}/setup-links")
@PreAuthorize("isAuthenticated()")
public class OrganizationSetupLinkController extends BaseApiController {
    private final OrganizationSetupLinkAppService links;

    public OrganizationSetupLinkController(ApiResponseFactory responses, OrganizationSetupLinkAppService links) {
        super(responses);
        this.links = links;
    }

    @GetMapping
    @Operation(operationId = "listOrganizationSetupLinks", summary = "List organization enterprise setup links")
    public ApiResponse<List<OrganizationSetupLinkResponse>> list(
            @PathVariable String organizationId,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read", links.list(organizationId, principal.userId()));
    }

    @PostMapping
    @RateLimit(category = "organization-setup-link-create", authenticated = 10, windowSeconds = 60)
    @Operation(operationId = "createOrganizationSetupLink", summary = "Create a temporary enterprise setup link")
    public ApiResponse<OrganizationSetupLinkResponse> create(
            @PathVariable String organizationId,
            @Valid @RequestBody OrganizationSetupLinkCreateRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created", links.create(organizationId, principal.userId(), request));
    }

    @PostMapping("/{linkId}/reissue")
    @RateLimit(category = "organization-setup-link-reissue", authenticated = 10, windowSeconds = 60)
    @Operation(operationId = "reissueOrganizationSetupLink", summary = "Reissue an enterprise setup link")
    public ApiResponse<OrganizationSetupLinkResponse> reissue(
            @PathVariable String organizationId,
            @PathVariable String linkId,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created", links.reissue(organizationId, linkId, principal.userId()));
    }

    @PostMapping("/{linkId}/revoke")
    @Operation(operationId = "revokeOrganizationSetupLink", summary = "Revoke an enterprise setup link")
    public ApiResponse<OrganizationSetupLinkResponse> revoke(
            @PathVariable String organizationId,
            @PathVariable String linkId,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated", links.revoke(organizationId, linkId, principal.userId()));
    }
}
