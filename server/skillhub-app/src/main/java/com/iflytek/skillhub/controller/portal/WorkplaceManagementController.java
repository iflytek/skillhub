package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.connection.workplace.Workplace;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.controller.EnterpriseLoginDiscoveryController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.CasRegistrationListItem;
import com.iflytek.skillhub.dto.CasRegistrationRequest;
import com.iflytek.skillhub.dto.LdapRegistrationCandidateResponse;
import com.iflytek.skillhub.dto.LdapRegistrationResponse;
import com.iflytek.skillhub.dto.LoginConnectionResponse;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.dto.WorkplaceLoginConnectionRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import com.iflytek.skillhub.service.EnterpriseConnectionAppService;
import com.iflytek.skillhub.service.WorkplaceLoginService;
import com.iflytek.skillhub.service.WorkplaceRegistrationService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
@RequestMapping("/api/v1/organizations/{organizationId}/login-connections")
@PreAuthorize("isAuthenticated()")
public class WorkplaceManagementController extends BaseApiController {
    private static final String PROVIDER = "/{provider:wecom}";
    private static final String CONNECTION = "/{connectionId}" + PROVIDER;
    private static final String REGISTRATIONS = CONNECTION + "-registrations";
    private final EnterpriseConnectionAppService management;
    private final WorkplaceLoginService login;
    private final WorkplaceRegistrationService dingtalk;
    private final WorkplaceRegistrationService wecom;
    private final EnterpriseIdentityRolloutProperties rollout;

    public WorkplaceManagementController(ApiResponseFactory responses, EnterpriseConnectionAppService management,
            WorkplaceLoginService login, EnterpriseIdentityRolloutProperties rollout,
            @Qualifier("dingtalkRegistration") WorkplaceRegistrationService dingtalk,
            @Qualifier("wecomRegistration") WorkplaceRegistrationService wecom) {
        super(responses);
        this.management = management;
        this.login = login;
        this.rollout = rollout;
        this.dingtalk = dingtalk;
        this.wecom = wecom;
    }

    @PostMapping(PROVIDER)
    public ApiResponse<LoginConnectionResponse> createWorkplaceLoginConnection(
            @PathVariable String organizationId, @PathVariable String provider,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @Valid @RequestBody WorkplaceLoginConnectionRequest.Create input) {
        return ok("response.success.created", management.createWorkplace(organizationId,
                Workplace.fromKey(provider), input, principal.userId()));
    }

    @PostMapping(CONNECTION + "-revisions")
    public ApiResponse<LoginConnectionResponse> createWorkplaceLoginRevision(
            @PathVariable String organizationId, @PathVariable String connectionId, @PathVariable String provider,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @Valid @RequestBody WorkplaceLoginConnectionRequest.Revision input) {
        return ok("response.success.created", management.createWorkplaceRevision(organizationId,
                Workplace.fromKey(provider), connectionId, input, principal.userId()));
    }

    @GetMapping(CONNECTION + "-trial")
    public ResponseEntity<Void> startWorkplaceTrial(@PathVariable String organizationId,
            @PathVariable String connectionId, @PathVariable String provider, @RequestParam String revisionId,
            @RequestParam(required = false) String returnTo, HttpServletRequest request) {
        String base = rollout.callbackBasePath();
        var redirect = ResponseEntity.status(HttpStatus.FOUND).cacheControl(CacheControl.noStore())
                .header("Referrer-Policy", "no-referrer");
        try {
            var start = login.trial(Workplace.fromKey(provider), organizationId, connectionId, revisionId,
                    returnTo == null ? "/dashboard/organizations" : returnTo, request);
            return redirect.location(start.authorizationUri()).header(HttpHeaders.SET_COOKIE,
                    EnterpriseLoginDiscoveryController.workplaceCookie(base, start)).build();
        } catch (RuntimeException rejected) {
            return redirect.header(HttpHeaders.LOCATION,
                    base + "/dashboard/organizations?" + provider + "Trial=unavailable").build();
        }
    }

    @PostMapping(REGISTRATIONS)
    public ApiResponse<LdapRegistrationResponse> createWorkplaceRegistration(
            @PathVariable String organizationId, @PathVariable String connectionId, @PathVariable String provider,
            @AuthenticationPrincipal PlatformPrincipal principal, @Valid @RequestBody CasRegistrationRequest input) {
        return ok("response.success.created", registrations(provider).register(organizationId, connectionId,
                principal.userId(), input));
    }

    @GetMapping(REGISTRATIONS)
    public ResponseEntity<ApiResponse<PageResponse<CasRegistrationListItem>>> listWorkplaceRegistrations(
            @PathVariable String organizationId, @PathVariable String connectionId, @PathVariable String provider,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        var result = registrations(provider).list(organizationId, connectionId, principal.userId(), page, size);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ok("response.success.read", result));
    }

    @GetMapping(REGISTRATIONS + "/candidates")
    public ResponseEntity<ApiResponse<PageResponse<LdapRegistrationCandidateResponse>>> listWorkplaceCandidates(
            @PathVariable String organizationId, @PathVariable String connectionId, @PathVariable String provider,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        var result = registrations(provider).candidates(organizationId, connectionId, principal.userId(), page, size);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ok("response.success.read", result));
    }

    @DeleteMapping(REGISTRATIONS + "/{registrationId}")
    public ApiResponse<Void> revokeWorkplaceRegistration(@PathVariable String organizationId,
            @PathVariable String connectionId, @PathVariable String provider, @PathVariable String registrationId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        registrations(provider).revoke(organizationId, connectionId, principal.userId(), registrationId);
        return ok("response.success.deleted", null);
    }

    private WorkplaceRegistrationService registrations(String provider) {
        return switch (Workplace.fromKey(provider)) {
            case DINGTALK -> dingtalk;
            case WECOM -> wecom;
        };
    }
}
