package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.CasLoginConnectionRequest;
import com.iflytek.skillhub.dto.ConfirmedConnectionActionRequest;
import com.iflytek.skillhub.dto.GatewayLoginConnection;
import com.iflytek.skillhub.dto.LdapLoginConnectionRequest;
import com.iflytek.skillhub.dto.LoginConnectionCreateRequest;
import com.iflytek.skillhub.dto.LoginConnectionManagementResponse;
import com.iflytek.skillhub.dto.LoginConnectionResponse;
import com.iflytek.skillhub.dto.LoginConnectionRevisionCreateRequest;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.controller.EnterpriseLoginDiscoveryController;
import com.iflytek.skillhub.dto.DingTalkLoginConnectionRequest;
import com.iflytek.skillhub.dto.FeishuLoginConnectionRequest;
import com.iflytek.skillhub.dto.LoginConnectionSecretRequest;
import com.iflytek.skillhub.dto.LoginConnectionTestResponse;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.ratelimit.RateLimit;
import com.iflytek.skillhub.service.EnterpriseConnectionAppService;
import com.iflytek.skillhub.service.DingTalkLoginStartService;
import com.iflytek.skillhub.service.FeishuLoginStartService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import jakarta.validation.Valid;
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
@RequestMapping("/api/v1/organizations/{organizationId}/login-connections")
@PreAuthorize("isAuthenticated()")
public class EnterpriseConnectionController extends BaseApiController {
    private final EnterpriseConnectionAppService connections;
    private final FeishuLoginStartService feishuStart;
    private final DingTalkLoginStartService dingtalkStart;
    private final EnterpriseIdentityRolloutProperties rollout;

    public EnterpriseConnectionController(
            EnterpriseConnectionAppService connections, FeishuLoginStartService feishuStart,
            DingTalkLoginStartService dingtalkStart,
            EnterpriseIdentityRolloutProperties rollout, ApiResponseFactory responseFactory
    ) {
        super(responseFactory);
        this.connections = connections;
        this.feishuStart = feishuStart;
        this.dingtalkStart = dingtalkStart;
        this.rollout = rollout;
    }

    @GetMapping("/{connectionId}/feishu-trial")
    public ResponseEntity<Void> startFeishuTrial(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @RequestParam String revisionId, @RequestParam(required = false) String returnTo,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        try {
            var trial = feishuStart.startTrial(organizationId, connectionId, revisionId, principal.userId(), returnTo);
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, trial.authorizationUri().toString())
                    .header(HttpHeaders.SET_COOKIE, EnterpriseLoginDiscoveryController.authorizationBindingCookie(
                            rollout.callbackBasePath(), trial.publicHandle(), trial.browserBinding()))
                    .build();
        } catch (RuntimeException rejected) {
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, "/dashboard/organizations?feishuTrial=unavailable").build();
        }
    }

    @GetMapping("/{connectionId}/dingtalk-trial")
    public ResponseEntity<Void> startDingTalkTrial(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @RequestParam String revisionId, @RequestParam(required = false) String returnTo,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        try {
            var trial = dingtalkStart.startTrial(organizationId, connectionId, revisionId, principal.userId(), returnTo);
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, trial.authorizationUri().toString())
                    .header(HttpHeaders.SET_COOKIE, EnterpriseLoginDiscoveryController.authorizationBindingCookie(
                            rollout.callbackBasePath(), trial.publicHandle(), trial.browserBinding()))
                    .build();
        } catch (RuntimeException rejected) {
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, "/dashboard/organizations?dingtalkTrial=unavailable").build();
        }
    }

    @GetMapping("/management")
    public ApiResponse<LoginConnectionManagementResponse> getLoginConnectionManagement(
            @PathVariable String organizationId, @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read", connections.management(organizationId, principal.userId()));
    }

    @GetMapping("/{connectionId}")
    public ApiResponse<LoginConnectionResponse> getLoginConnection(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read", connections.get(organizationId, connectionId, principal.userId()));
    }

    @PostMapping("/gateway")
    public ApiResponse<LoginConnectionResponse> createGatewayConnection(@PathVariable String organizationId,
            @AuthenticationPrincipal PlatformPrincipal principal, @Valid @RequestBody GatewayLoginConnection.CreateGatewayConnection input) {
        return ok("response.success.created", connections.createGateway(organizationId, input, principal.userId()));
    }

    @PostMapping("/{connectionId}/gateway-revisions")
    public ApiResponse<LoginConnectionResponse> reviseGatewayConnection(@PathVariable String organizationId,
            @PathVariable String connectionId, @AuthenticationPrincipal PlatformPrincipal principal,
            @Valid @RequestBody GatewayLoginConnection.ReviseGatewayConnection input) {
        return ok("response.success.created", connections.reviseGateway(organizationId, connectionId, input, principal.userId()));
    }

    @GetMapping("/{connectionId}/gateway-revisions")
    public ApiResponse<PageResponse<LoginConnectionResponse.LoginConnectionRevisionResponse>> listGatewayRevisions(
            @PathVariable String organizationId, @PathVariable String connectionId, @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok("response.success.read", connections.gatewayRevisions(organizationId, connectionId, principal.userId(), page, size));
    }

    @PostMapping
    public ApiResponse<LoginConnectionResponse> createLoginConnection(
            @PathVariable String organizationId, @Valid @RequestBody LoginConnectionCreateRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created", connections.create(organizationId, request, principal.userId()));
    }

    @PostMapping("/{connectionId}/revisions")
    public ApiResponse<LoginConnectionResponse> createLoginConnectionRevision(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @Valid @RequestBody LoginConnectionRevisionCreateRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created",
                connections.createRevision(organizationId, connectionId, request, principal.userId()));
    }

    @PostMapping("/ldap")
    public ApiResponse<LoginConnectionResponse> createLdapLoginConnection(
            @PathVariable String organizationId, @Valid @RequestBody LdapLoginConnectionRequest.Create request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created", connections.createLdap(organizationId, request, principal.userId()));
    }

    @PostMapping("/{connectionId}/ldap-revisions")
    public ApiResponse<LoginConnectionResponse> createLdapLoginConnectionRevision(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @Valid @RequestBody LdapLoginConnectionRequest.Revision request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created",
                connections.createLdapRevision(organizationId, connectionId, request, principal.userId()));
    }

    @GetMapping("/{connectionId}/ldap-revisions")
    public ApiResponse<PageResponse<LoginConnectionResponse.LoginConnectionRevisionResponse>> listLdapLoginConnectionRevisions(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read", connections.ldapRevisions(organizationId, connectionId,
                principal.userId(), page, size));
    }

    @PostMapping("/cas")
    public ApiResponse<LoginConnectionResponse> createCasLoginConnection(
            @PathVariable String organizationId, @Valid @RequestBody CasLoginConnectionRequest.Create request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created", connections.createCas(organizationId, request, principal.userId()));
    }

    @PostMapping("/{connectionId}/cas-revisions")
    public ApiResponse<LoginConnectionResponse> createCasLoginConnectionRevision(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @Valid @RequestBody CasLoginConnectionRequest.Revision request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created",
                connections.createCasRevision(organizationId, connectionId, request, principal.userId()));
    }

    @PostMapping("/feishu")
    public ApiResponse<LoginConnectionResponse> createFeishuLoginConnection(
            @PathVariable String organizationId, @Valid @RequestBody FeishuLoginConnectionRequest.Create request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created", connections.createFeishu(organizationId, request, principal.userId()));
    }

    @PostMapping("/{connectionId}/feishu-revisions")
    public ApiResponse<LoginConnectionResponse> createFeishuLoginConnectionRevision(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @Valid @RequestBody FeishuLoginConnectionRequest.Revision request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created",
                connections.createFeishuRevision(organizationId, connectionId, request, principal.userId()));
    }

    @PostMapping("/dingtalk")
    public ApiResponse<LoginConnectionResponse> createDingTalkLoginConnection(
            @PathVariable String organizationId,
            @Valid @RequestBody DingTalkLoginConnectionRequest.Create request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created", connections.createDingTalk(organizationId, request, principal.userId()));
    }

    @PostMapping("/{connectionId}/dingtalk-revisions")
    public ApiResponse<LoginConnectionResponse> createDingTalkLoginConnectionRevision(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @Valid @RequestBody DingTalkLoginConnectionRequest.Revision request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created",
                connections.createDingTalkRevision(organizationId, connectionId, request, principal.userId()));
    }

    @GetMapping("/{connectionId}/cas-revisions")
    public ApiResponse<PageResponse<LoginConnectionResponse.LoginConnectionRevisionResponse>> listCasLoginConnectionRevisions(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read", connections.casRevisions(organizationId, connectionId,
                principal.userId(), page, size));
    }

    @PostMapping("/{connectionId}/revisions/{revisionId}/secret")
    public ApiResponse<LoginConnectionResponse> writeLoginConnectionSecret(
            @PathVariable String organizationId, @PathVariable String connectionId, @PathVariable String revisionId,
            @Valid @RequestBody LoginConnectionSecretRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated",
                connections.writeSecret(organizationId, connectionId, revisionId, request, principal.userId()));
    }

    @PostMapping("/{connectionId}/revisions/{revisionId}/test")
    public ApiResponse<LoginConnectionTestResponse> testLoginConnectionRevision(
            @PathVariable String organizationId, @PathVariable String connectionId, @PathVariable String revisionId,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated",
                connections.testRevision(organizationId, connectionId, revisionId, principal.userId()));
    }

    @PostMapping("/{connectionId}/revisions/{revisionId}/ldap-employee-check")
    @RateLimit(category = "ldap-employee-check", authenticated = 20)
    public ApiResponse<LoginConnectionTestResponse> checkLdapEmployee(
            @PathVariable String organizationId, @PathVariable String connectionId, @PathVariable String revisionId,
            @Valid @RequestBody LdapLoginConnectionRequest.LdapEmployeeCheckRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated", connections.checkLdapEmployee(
                organizationId, connectionId, revisionId, principal.userId(), request.username()));
    }

    @PostMapping("/{connectionId}/revisions/{revisionId}/activate")
    public ApiResponse<LoginConnectionResponse> activateLoginConnectionRevision(
            @PathVariable String organizationId, @PathVariable String connectionId, @PathVariable String revisionId,
            @Valid @RequestBody ConfirmedConnectionActionRequest confirmation,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated",
                connections.activate(organizationId, connectionId, revisionId, principal.userId()));
    }

    @PostMapping("/{connectionId}/suspend")
    public ApiResponse<LoginConnectionResponse> suspendLoginConnection(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @Valid @RequestBody ConfirmedConnectionActionRequest confirmation,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated", connections.suspend(organizationId, connectionId, principal.userId()));
    }

    @PostMapping("/{connectionId}/revisions/{revisionId}/resume")
    public ApiResponse<LoginConnectionResponse> resumeLoginConnection(
            @PathVariable String organizationId, @PathVariable String connectionId, @PathVariable String revisionId,
            @Valid @RequestBody ConfirmedConnectionActionRequest confirmation,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated",
                connections.resume(organizationId, connectionId, revisionId, principal.userId()));
    }

    @PostMapping("/{connectionId}/disable")
    public ApiResponse<LoginConnectionResponse> disableLoginConnection(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @Valid @RequestBody ConfirmedConnectionActionRequest confirmation,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated", connections.disable(organizationId, connectionId, principal.userId()));
    }
}
