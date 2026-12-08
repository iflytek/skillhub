package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.CasRegistrationListItem;
import com.iflytek.skillhub.dto.CasRegistrationRequest;
import com.iflytek.skillhub.dto.ConfirmedConnectionActionRequest;
import com.iflytek.skillhub.dto.LdapBindingResponse;
import com.iflytek.skillhub.dto.LdapRegistrationCandidateResponse;
import com.iflytek.skillhub.dto.LdapRegistrationResponse;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.service.CasRegistrationService;
import com.iflytek.skillhub.service.LdapBindingManagementService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.http.CacheControl;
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
public class CasIdentityManagementController extends BaseApiController {
    private final CasRegistrationService registrations;
    private final LdapBindingManagementService bindings;

    public CasIdentityManagementController(CasRegistrationService registrations, LdapBindingManagementService bindings,
                                           ApiResponseFactory responses) {
        super(responses);
        this.registrations = registrations;
        this.bindings = bindings;
    }

    @PostMapping("/cas-registrations")
    public ApiResponse<LdapRegistrationResponse> createCasRegistration(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal, @Valid @RequestBody CasRegistrationRequest input) {
        return ok("response.success.created", registrations.register(organizationId, connectionId, principal.userId(), input));
    }

    @GetMapping("/cas-registrations")
    public ResponseEntity<ApiResponse<PageResponse<CasRegistrationListItem>>> listCasRegistrations(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        var result = registrations.list(organizationId, connectionId, principal.userId(), page, size);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ok("response.success.read", result));
    }

    @GetMapping("/cas-registrations/candidates")
    public ApiResponse<PageResponse<LdapRegistrationCandidateResponse>> listCasRegistrationCandidates(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok("response.success.read", registrations.candidates(organizationId, connectionId, principal.userId(), page, size));
    }

    @DeleteMapping("/cas-registrations/{registrationId}")
    public ApiResponse<Void> revokeCasRegistration(@PathVariable String organizationId, @PathVariable String connectionId,
            @PathVariable String registrationId, @AuthenticationPrincipal PlatformPrincipal principal) {
        registrations.revoke(organizationId, connectionId, principal.userId(), registrationId);
        return ok("response.success.deleted", null);
    }

    @GetMapping("/cas-bindings")
    public ApiResponse<PageResponse<LdapBindingResponse>> listCasBindings(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read", bindings.listCas(organizationId, connectionId, principal.userId(), page, size));
    }

    @PostMapping("/cas-bindings/{bindingId}/revoke")
    public ApiResponse<Void> revokeCasBinding(@PathVariable String organizationId, @PathVariable String connectionId,
            @PathVariable String bindingId, @Valid @RequestBody ConfirmedConnectionActionRequest confirmation,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        bindings.revokeCas(organizationId, connectionId, bindingId, principal.userId());
        return ok("response.success.updated", null);
    }
}
