package com.iflytek.skillhub.controller;

import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.OrganizationDingTalkOidcLinkStartRequest;
import com.iflytek.skillhub.dto.OrganizationOidcLinkOptionsResponse;
import com.iflytek.skillhub.dto.OrganizationOidcLinkStartRequest;
import com.iflytek.skillhub.dto.OrganizationOidcLinkStartResponse;
import com.iflytek.skillhub.service.DingTalkSelfLinkService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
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
@RequestMapping("/api/v1/organizations/{organizationId}/dingtalk-link")
@PreAuthorize("isAuthenticated()")
public class OrganizationDingTalkSelfLinkController extends BaseApiController {
    private final DingTalkSelfLinkService selfLinks;
    private final EnterpriseIdentityRolloutProperties rollout;

    public OrganizationDingTalkSelfLinkController(ApiResponseFactory responseFactory,
                                                  DingTalkSelfLinkService selfLinks,
                                                  EnterpriseIdentityRolloutProperties rollout) {
        super(responseFactory);
        this.selfLinks = selfLinks;
        this.rollout = rollout;
    }

    @GetMapping("/options")
    public ResponseEntity<ApiResponse<OrganizationOidcLinkOptionsResponse>> getDingTalkLinkOptions(
            @PathVariable String organizationId, HttpServletRequest request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ok("response.success.read", selfLinks.options(organizationId, request)));
    }

    @PostMapping("/oidc/start")
    public ResponseEntity<ApiResponse<OrganizationOidcLinkStartResponse>> startDingTalkOidcProof(
            @PathVariable String organizationId,
            @Valid @RequestBody OrganizationDingTalkOidcLinkStartRequest input,
            HttpServletRequest request
    ) {
        var result = selfLinks.startOidc(organizationId, input.publicHandle(), request);
        String cookie = EnterpriseLoginDiscoveryController.originalProofCookie(rollout.callbackBasePath(), result);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookie)
                .body(ok("response.success", new OrganizationOidcLinkStartResponse(
                        result.authorizationUri().toString())));
    }

    @PostMapping("/start")
    public ResponseEntity<ApiResponse<OrganizationOidcLinkStartResponse>> startDingTalkLink(
            @PathVariable String organizationId,
            @Valid @RequestBody OrganizationOidcLinkStartRequest input,
            HttpServletRequest request
    ) {
        var result = selfLinks.start(organizationId, input.publicHandle(), input.password(), request);
        String cookie = EnterpriseLoginDiscoveryController.authorizationBindingCookie(
                rollout.callbackBasePath(), input.publicHandle(), result.browserBinding());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookie)
                .body(ok("response.success", new OrganizationOidcLinkStartResponse(
                        result.authorizationUri().toString())));
    }
}
