package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.CasRegistrationListItem;
import com.iflytek.skillhub.dto.CasRegistrationRequest;
import com.iflytek.skillhub.dto.LdapRegistrationCandidateResponse;
import com.iflytek.skillhub.dto.LdapRegistrationResponse;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.service.GatewayRegistrationService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.http.ResponseEntity;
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
@RequestMapping("/api/v1/organizations/{organizationId}/login-connections/{connectionId}")
@PreAuthorize("isAuthenticated()")
public class GatewayIdentityManagementController extends BaseApiController {
    private final GatewayRegistrationService registrations;
    public GatewayIdentityManagementController(GatewayRegistrationService registrations,
                                           ApiResponseFactory responses) {
        super(responses);
        this.registrations = registrations;
    }

    @PostMapping("/gateway-registrations")
    public ApiResponse<LdapRegistrationResponse> createGatewayRegistration(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal, @Valid @RequestBody CasRegistrationRequest input) {
        return ok("response.success.created", registrations.register(organizationId, connectionId, principal.userId(), input));
    }

    @GetMapping("/gateway-registrations")
    public ResponseEntity<ApiResponse<PageResponse<CasRegistrationListItem>>> listGatewayRegistrations(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        var result = registrations.list(organizationId, connectionId, principal.userId(), page, size);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ok("response.success.read", result));
    }

    @GetMapping("/gateway-registrations/candidates")
    public ApiResponse<PageResponse<LdapRegistrationCandidateResponse>> listGatewayRegistrationCandidates(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok("response.success.read", registrations.candidates(organizationId, connectionId, principal.userId(), page, size));
    }

    @DeleteMapping("/gateway-registrations/{registrationId}")
    public ApiResponse<Void> revokeGatewayRegistration(@PathVariable String organizationId, @PathVariable String connectionId,
            @PathVariable String registrationId, @AuthenticationPrincipal PlatformPrincipal principal) {
        registrations.revoke(organizationId, connectionId, principal.userId(), registrationId);
        return ok("response.success.deleted", null);
    }
}
