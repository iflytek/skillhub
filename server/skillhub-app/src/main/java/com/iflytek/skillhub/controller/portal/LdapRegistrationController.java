package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.LdapRegistrationCandidateResponse;
import com.iflytek.skillhub.dto.LdapRegistrationConfirmRequest;
import com.iflytek.skillhub.dto.LdapRegistrationListItem;
import com.iflytek.skillhub.dto.LdapRegistrationLookupRequest;
import com.iflytek.skillhub.dto.LdapRegistrationLookupResponse;
import com.iflytek.skillhub.dto.LdapRegistrationResponse;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.service.LdapRegistrationService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations/{organizationId}/login-connections/{connectionId}/ldap-registrations")
@PreAuthorize("isAuthenticated()")
public class LdapRegistrationController extends BaseApiController {
    private final LdapRegistrationService registrations;

    public LdapRegistrationController(LdapRegistrationService registrations, ApiResponseFactory responses) {
        super(responses);
        this.registrations = registrations;
    }

    @PostMapping("/lookup")
    public ResponseEntity<ApiResponse<LdapRegistrationLookupResponse>> lookupLdapRegistration(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal, @Valid @RequestBody LdapRegistrationLookupRequest input) {
        var result = registrations.lookup(organizationId, connectionId, principal.userId(), input);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ok("response.success.read", result));
    }

    @PostMapping("/confirm")
    public ApiResponse<LdapRegistrationResponse> confirmLdapRegistration(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal, @Valid @RequestBody LdapRegistrationConfirmRequest input) {
        return ok("response.success.created", registrations.confirm(organizationId, connectionId, principal.userId(), input));
    }

    @GetMapping
    public ApiResponse<PageResponse<LdapRegistrationListItem>> listLdapRegistrations(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok("response.success.read", registrations.list(organizationId, connectionId, principal.userId(), page, size));
    }

    @GetMapping("/candidates")
    public ApiResponse<PageResponse<LdapRegistrationCandidateResponse>> listLdapRegistrationCandidates(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok("response.success.read", registrations.candidates(organizationId, connectionId, principal.userId(), page, size));
    }

    @PostMapping("/{registrationId}/revoke")
    public ApiResponse<Void> revokeLdapRegistration(@PathVariable String organizationId, @PathVariable String connectionId,
            @PathVariable String registrationId, @AuthenticationPrincipal PlatformPrincipal principal) {
        registrations.revoke(organizationId, connectionId, principal.userId(), registrationId);
        return ok("response.success.deleted", null);
    }
}
