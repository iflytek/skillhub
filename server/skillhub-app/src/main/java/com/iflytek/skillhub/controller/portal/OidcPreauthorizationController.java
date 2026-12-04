package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.OidcPreauthorizationCandidateResponse;
import com.iflytek.skillhub.dto.OidcPreauthorizationRequest;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.service.OidcPreauthorizationService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations/{organizationId}/oidc-preauthorizations")
@PreAuthorize("isAuthenticated()")
public class OidcPreauthorizationController extends BaseApiController {
    private final OidcPreauthorizationService service;

    public OidcPreauthorizationController(OidcPreauthorizationService service, ApiResponseFactory responses) {
        super(responses);
        this.service = service;
    }

    @GetMapping("/candidates")
    public ApiResponse<PageResponse<OidcPreauthorizationCandidateResponse>> listOidcPreauthorizationCandidates(
            @PathVariable String organizationId, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size, @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read", service.candidates(organizationId, principal.userId(), page, size));
    }

    @PostMapping
    public ApiResponse<OidcPreauthorizationCandidateResponse> createOidcPreauthorization(
            @PathVariable String organizationId, @Valid @RequestBody OidcPreauthorizationRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.created", service.create(organizationId, principal.userId(), request));
    }

    @DeleteMapping("/{claimId}")
    public ApiResponse<Void> revokeOidcPreauthorization(@PathVariable String organizationId,
            @PathVariable String claimId, @AuthenticationPrincipal PlatformPrincipal principal) {
        service.revoke(organizationId, principal.userId(), claimId);
        return ok("response.success.deleted", null);
    }
}
