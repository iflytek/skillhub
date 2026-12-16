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
import com.iflytek.skillhub.dto.SamlConnectionAuditItemResponse;
import com.iflytek.skillhub.service.SamlConnectionAuditQueryService;
import com.iflytek.skillhub.service.SamlRegistrationService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.time.Instant;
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
public class SamlIdentityManagementController extends BaseApiController {
    private final SamlRegistrationService registrations;
    private final SamlConnectionAuditQueryService audits;
    public SamlIdentityManagementController(SamlRegistrationService registrations,
                                           SamlConnectionAuditQueryService audits,
                                           ApiResponseFactory responses) {
        super(responses);
        this.registrations = registrations;
        this.audits = audits;
    }

    @PostMapping("/saml-registrations")
    public ApiResponse<LdapRegistrationResponse> createSamlRegistration(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal, @Valid @RequestBody CasRegistrationRequest input) {
        return ok("response.success.created", registrations.register(organizationId, connectionId, principal.userId(), input));
    }

    @GetMapping("/saml-registrations")
    public ResponseEntity<ApiResponse<PageResponse<CasRegistrationListItem>>> listSamlRegistrations(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        var result = registrations.list(organizationId, connectionId, principal.userId(), page, size);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ok("response.success.read", result));
    }

    @GetMapping("/saml-registrations/candidates")
    public ApiResponse<PageResponse<LdapRegistrationCandidateResponse>> listSamlRegistrationCandidates(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok("response.success.read", registrations.candidates(organizationId, connectionId, principal.userId(), page, size));
    }

    @DeleteMapping("/saml-registrations/{registrationId}")
    public ApiResponse<Void> revokeSamlRegistration(@PathVariable String organizationId, @PathVariable String connectionId,
            @PathVariable String registrationId, @AuthenticationPrincipal PlatformPrincipal principal) {
        registrations.revoke(organizationId, connectionId, principal.userId(), registrationId);
        return ok("response.success.deleted", null);
    }
    @GetMapping("/audit")
    @Operation(summary = "List SAML, DingTalk, WeCom or gateway connection audit events",
            description = "Returns an organization- and connection-scoped audit projection without raw detail JSON.")
    public ResponseEntity<ApiResponse<PageResponse<SamlConnectionAuditItemResponse>>> listSamlAudit(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String revision,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String result,
            @RequestParam(required = false) String requestId,
            @RequestParam(required = false) Instant startTime,
            @RequestParam(required = false) Instant endTime) {
        var response = audits.list(organizationId, connectionId, principal.userId(), page, size,
                revision, category, result, requestId, startTime, endTime);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ok("response.success.read", response));
    }

}
