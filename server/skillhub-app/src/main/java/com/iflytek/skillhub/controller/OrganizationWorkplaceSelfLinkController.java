package com.iflytek.skillhub.controller;

import com.iflytek.skillhub.auth.connection.workplace.Workplace;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.OrganizationOidcLinkOptionsResponse;
import com.iflytek.skillhub.dto.OrganizationOidcLinkStartRequest;
import com.iflytek.skillhub.dto.OrganizationOidcLinkStartResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import com.iflytek.skillhub.service.WorkplaceLoginService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations/{organizationId}/{provider:dingtalk|wecom}-link")
@PreAuthorize("isAuthenticated()")
public class OrganizationWorkplaceSelfLinkController extends BaseApiController {
    private final WorkplaceLoginService login;
    private final EnterpriseIdentityRolloutProperties rollout;

    public OrganizationWorkplaceSelfLinkController(ApiResponseFactory responses, WorkplaceLoginService login,
            EnterpriseIdentityRolloutProperties rollout) {
        super(responses);
        this.login = login;
        this.rollout = rollout;
    }

    @GetMapping("/options")
    public ResponseEntity<ApiResponse<OrganizationOidcLinkOptionsResponse>> getWorkplaceLinkOptions(
            @PathVariable String organizationId, @PathVariable String provider, HttpServletRequest request) {
        var result = login.options(Workplace.fromKey(provider), organizationId, request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ok("response.success.read", result));
    }

    @PostMapping("/start")
    public ResponseEntity<ApiResponse<OrganizationOidcLinkStartResponse>> startWorkplaceLink(
            @PathVariable String organizationId, @PathVariable String provider,
            @Valid @RequestBody OrganizationOidcLinkStartRequest input, HttpServletRequest request) {
        var result = login.password(Workplace.fromKey(provider), organizationId, input.publicHandle(), input.password(), request);
        return redirect(result.authorizationUri().toString(),
                EnterpriseLoginDiscoveryController.workplaceCookie(rollout.callbackBasePath(), result));
    }

    @PostMapping("/oidc/start")
    public ResponseEntity<ApiResponse<OrganizationOidcLinkStartResponse>> startWorkplaceOidcProof(
            @PathVariable String organizationId, @PathVariable String provider,
            @Valid @RequestBody WorkplaceOidcLinkStartRequest input, HttpServletRequest request) {
        var result = login.oidc(Workplace.fromKey(provider), organizationId, input.publicHandle(), request);
        return redirect(result.authorizationUri().toString(),
                EnterpriseLoginDiscoveryController.originalProofCookie(rollout.callbackBasePath(), result));
    }

    private ResponseEntity<ApiResponse<OrganizationOidcLinkStartResponse>> redirect(String uri, String cookie) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header(HttpHeaders.SET_COOKIE, cookie)
                .body(ok("response.success", new OrganizationOidcLinkStartResponse(uri)));
    }

    public record WorkplaceOidcLinkStartRequest(@NotBlank @Size(max = 128) String publicHandle) {}
}
