package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.OrganizationDomainChallengeResponse;
import com.iflytek.skillhub.dto.OrganizationDomainCreateRequest;
import com.iflytek.skillhub.dto.OrganizationDomainDiscoveryRequest;
import com.iflytek.skillhub.dto.OrganizationDomainReissueRequest;
import com.iflytek.skillhub.dto.OrganizationDomainResponse;
import com.iflytek.skillhub.ratelimit.RateLimit;
import com.iflytek.skillhub.service.OrganizationDomainAppService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations/{organizationId}/domains")
@PreAuthorize("isAuthenticated()")
public class OrganizationDomainController extends BaseApiController {
    private final OrganizationDomainAppService domains;

    public OrganizationDomainController(ApiResponseFactory responses, OrganizationDomainAppService domains) {
        super(responses);
        this.domains = domains;
    }

    @GetMapping
    @Operation(operationId = "listOrganizationDomains", summary = "List organization domain claims")
    public ApiResponse<List<OrganizationDomainResponse>> list(@PathVariable String organizationId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read", domains.list(organizationId, principal.userId()));
    }

    @PostMapping
    @Operation(operationId = "createOrganizationDomain", summary = "Claim an organization domain")
    public ApiResponse<OrganizationDomainChallengeResponse> create(@PathVariable String organizationId,
            @RequestBody OrganizationDomainCreateRequest request, @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.created", domains.create(organizationId, request.domain(), principal.userId()));
    }

    @PostMapping("/{domainId}/reissue")
    @Operation(operationId = "reissueOrganizationDomainChallenge", summary = "Issue a new DNS TXT challenge")
    public ApiResponse<OrganizationDomainChallengeResponse> reissue(@PathVariable String organizationId,
            @PathVariable String domainId, @Valid @RequestBody OrganizationDomainReissueRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated", domains.reissue(organizationId, domainId, request.version(), principal.userId()));
    }

    @PostMapping("/{domainId}/verify")
    @RateLimit(category = "organization-domain-verify", authenticated = 10, windowSeconds = 60)
    @Operation(operationId = "verifyOrganizationDomain", summary = "Check the current DNS TXT challenge")
    public ApiResponse<OrganizationDomainResponse> verify(@PathVariable String organizationId,
            @PathVariable String domainId, @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated", domains.verify(organizationId, domainId, principal.userId()));
    }

    @PutMapping("/{domainId}/discovery")
    @Operation(operationId = "setOrganizationDomainDiscovery", summary = "Set public email discovery for a verified domain")
    public ApiResponse<OrganizationDomainResponse> discovery(@PathVariable String organizationId,
            @PathVariable String domainId, @Valid @RequestBody OrganizationDomainDiscoveryRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated", domains.setDiscovery(organizationId, domainId, request.enabled(), principal.userId()));
    }

    @PostMapping("/{domainId}/disable")
    @Operation(operationId = "disableOrganizationDomain", summary = "Disable and release a domain claim")
    public ApiResponse<OrganizationDomainResponse> disable(@PathVariable String organizationId,
            @PathVariable String domainId, @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated", domains.disable(organizationId, domainId, principal.userId()));
    }
}
