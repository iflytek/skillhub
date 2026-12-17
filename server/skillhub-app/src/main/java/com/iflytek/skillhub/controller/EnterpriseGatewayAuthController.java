package com.iflytek.skillhub.controller;

import com.iflytek.skillhub.auth.connection.gateway.GatewayAccessProperties;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.EnterpriseGatewayAuthDtos.GatewayAuthorizationResponse;
import com.iflytek.skillhub.dto.EnterpriseGatewayAuthDtos.GatewayCompletionResponse;
import com.iflytek.skillhub.dto.EnterpriseGatewayAuthDtos.GatewayConfirmationResponse;
import com.iflytek.skillhub.dto.EnterpriseGatewayAuthDtos.GatewayPrepareRequest;
import com.iflytek.skillhub.dto.EnterpriseGatewayAuthDtos.GatewaySelfLinkOption;
import com.iflytek.skillhub.dto.EnterpriseGatewayAuthDtos.GatewayTrialRequest;
import com.iflytek.skillhub.ratelimit.RateLimit;
import com.iflytek.skillhub.service.EnterpriseGatewayFlowService;
import com.iflytek.skillhub.service.EnterpriseGatewayFlowService.Start;
import com.iflytek.skillhub.service.SamlOriginalAccountProofService.Method;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.Duration;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class EnterpriseGatewayAuthController extends BaseApiController {
    private static final String GATEWAY = "/api/v1/auth/enterprise/gateway/";
    private static final String CONFIRMATIONS = GATEWAY + "confirmations/";
    private static final String LINK = "/api/v1/organizations/{organizationId}/gateway-self-link";
    private static final String STATE_COOKIE = "SKILLHUB_GATEWAY_STATE_";
    private static final String CONFIRM_COOKIE = "SKILLHUB_GATEWAY_CONFIRMATION";
    private static final Duration COOKIE_AGE = Duration.ofMinutes(5);
    private static final String LOGIN_ERROR = "/login?enterpriseError=unavailable";
    private final EnterpriseGatewayFlowService flow;
    private final GatewayAccessProperties access;
    private final EnterpriseIdentityRolloutProperties oidcAccess;

    public EnterpriseGatewayAuthController(ApiResponseFactory responses, EnterpriseGatewayFlowService flow,
            GatewayAccessProperties access, EnterpriseIdentityRolloutProperties oidcAccess) {
        super(responses);
        this.flow = flow;
        this.access = access;
        this.oidcAccess = oidcAccess;
    }

    @GetMapping(GATEWAY + "{publicHandle}/start")
    @RateLimit(category = "auth-enterprise-gateway-start", authenticated = 30, anonymous = 15, windowSeconds = 60)
    public ResponseEntity<Void> startEnterpriseGatewayLogin(@PathVariable String publicHandle,
            @RequestParam(required = false) String returnTo, HttpServletRequest request) {
        try {
            return redirectToGateway(flow.startLogin(publicHandle, returnTo, request));
        } catch (RuntimeException unavailable) {
            return redirect(basePath() + LOGIN_ERROR).build();
        }
    }

    @Operation(requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
            content = @Content(mediaType = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
                    schema = @Schema(implementation = GatewayPostForm.class))))
    @PostMapping(value = GATEWAY + "{publicHandle}/callback", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    @RateLimit(category = "auth-enterprise-gateway-callback", authenticated = 60, anonymous = 60, windowSeconds = 60)
    public ResponseEntity<Void> receiveEnterpriseGatewayResponse(@PathVariable String publicHandle, HttpServletRequest request) {
        String base = basePath();
        if (request.getQueryString() != null || request.getHeader(HttpHeaders.AUTHORIZATION) != null
                || request.getParameterMap().size() != 2) {
            return redirect(base + LOGIN_ERROR).build();
        }
        String state = singleParameter(request, "state");
        String response = singleParameter(request, "assertion");
        if (state == null || state.length() != 43 || response == null) {
            return redirect(base + LOGIN_ERROR).build();
        }
        String binding = EnterpriseCasAuthController.singleCookie(request, STATE_COOKIE + state);
        try {
            var origins = request.getHeaders(HttpHeaders.ORIGIN);
            String origin = origins.hasMoreElements() ? origins.nextElement() : null;
            var result = flow.callback(publicHandle, state, binding, response, origins.hasMoreElements() ? null : origin);
            var redirect = redirect(base + result.destination());
            // Invalid responses leave the original request and browser proof available for the legitimate response.
            if (result.confirmation() != null) {
                var confirmation = result.confirmation();
                redirect.header(HttpHeaders.SET_COOKIE,
                        stateCookie(state, "", result.callback().getRawPath(), Duration.ZERO),
                        confirmationCookie(base, confirmation.handle(), confirmation.binding(), COOKIE_AGE));
            }
            return redirect.build();
        } catch (RuntimeException denied) {
            return redirect(base + LOGIN_ERROR).build();
        }
    }

    @GetMapping(LINK + "/options")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<List<GatewaySelfLinkOption>>> getGatewaySelfLinkOptions(
            @PathVariable String organizationId, HttpServletRequest request) {
        return noStore().body(ok("response.success.read", flow.linkOptions(organizationId, request)));
    }

    @PostMapping(value = LINK + "/{connectionId}/prepare", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("isAuthenticated()")
    @RateLimit(category = "auth-enterprise-gateway-self-link", authenticated = 10, anonymous = 5, windowSeconds = 60)
    public ResponseEntity<ApiResponse<GatewayAuthorizationResponse>> prepareGatewaySelfLink(@PathVariable String organizationId,
            @PathVariable String connectionId, @Valid @RequestBody GatewayPrepareRequest body, HttpServletRequest request) {
        if (body.method() == Method.OIDC) {
            if (body.currentPassword() != null) {
                throw new DomainBadRequestException("error.auth.enterprise.gatewayUnavailable");
            }
            var started = flow.prepareOidc(organizationId, connectionId, request);
            return authorizationResponse(started.authorizationUri().toString(),
                    EnterpriseLoginDiscoveryController.originalProofCookie(oidcAccess.callbackBasePath(), started));
        }
        if (body.currentPassword() == null || body.currentPassword().isEmpty()) {
            throw new DomainBadRequestException("error.auth.enterprise.linkPasswordInvalid");
        }
        var started = flow.preparePassword(organizationId, connectionId, body.currentPassword(), request);
        return authorizationResponse(started.authorizationUri().toString(), stateCookie(started));
    }

    @PostMapping(value = "/api/v1/organizations/{organizationId}/gateway-connections/{connectionId}/trial",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("isAuthenticated()")
    @RateLimit(category = "auth-enterprise-gateway-trial", authenticated = 15, anonymous = 5, windowSeconds = 60)
    public ResponseEntity<ApiResponse<GatewayAuthorizationResponse>> startGatewayDraftTrial(@PathVariable String organizationId,
            @PathVariable String connectionId, @Valid @RequestBody GatewayTrialRequest body, HttpServletRequest request) {
        var started = flow.startTrial(organizationId, connectionId, body.revision(), body.returnTo(), request);
        return authorizationResponse(started.authorizationUri().toString(), stateCookie(started));
    }

    @GetMapping(CONFIRMATIONS + "{attempt}")
    public ResponseEntity<ApiResponse<GatewayConfirmationResponse>> previewGatewayConfirmation(@PathVariable String attempt,
            HttpServletRequest request) {
        return noStore().body(ok("response.success.read", flow.preview(attempt, confirmationBinding(request), request)));
    }

    @PostMapping(CONFIRMATIONS + "{attempt}/accept")
    public ResponseEntity<ApiResponse<GatewayCompletionResponse>> acceptGatewayConfirmation(@PathVariable String attempt,
            HttpServletRequest request) {
        return completed(attempt, flow.accept(attempt, confirmationBinding(request), request));
    }

    @PostMapping(CONFIRMATIONS + "{attempt}/cancel")
    public ResponseEntity<ApiResponse<GatewayCompletionResponse>> cancelGatewayConfirmation(@PathVariable String attempt,
            HttpServletRequest request) {
        return completed(attempt, flow.cancel(attempt, confirmationBinding(request), request));
    }

    private ResponseEntity<ApiResponse<GatewayCompletionResponse>> completed(String attempt, String destination) {
        return noStore().header(HttpHeaders.SET_COOKIE, confirmationCookie(basePath(), attempt, "", Duration.ZERO))
                .body(ok("response.success", new GatewayCompletionResponse(destination)));
    }

    private ResponseEntity<ApiResponse<GatewayAuthorizationResponse>> authorizationResponse(String authorizationUrl, String cookie) {
        return noStore().header(HttpHeaders.SET_COOKIE, cookie)
                .body(ok("response.success", new GatewayAuthorizationResponse(authorizationUrl)));
    }

    private static String confirmationBinding(HttpServletRequest request) {
        return EnterpriseCasAuthController.singleCookie(request, CONFIRM_COOKIE);
    }

    private static String confirmationCookie(String base, String attempt, String binding, Duration age) {
        return EnterpriseCasAuthController.bindingCookie(CONFIRM_COOKIE, binding, base + CONFIRMATIONS + attempt, age, true);
    }

    public static ResponseEntity<Void> redirectToGateway(Start started) {
        return redirect(started.authorizationUri().toString()).header(HttpHeaders.SET_COOKIE, stateCookie(started)).build();
    }

    private static String stateCookie(Start started) {
        return stateCookie(started.ticket().handle(), started.ticket().binding(), started.callback().getRawPath(), COOKIE_AGE);
    }

    private static String stateCookie(String state, String binding, String path, Duration age) {
        return ResponseCookie.from(STATE_COOKIE + state, binding).path(path).maxAge(age)
                .httpOnly(true).secure(true).sameSite("None").build().toString();
    }

    private String basePath() {
        try {
            return access.publicBasePath();
        } catch (DomainBadRequestException invalidConfiguration) {
            return "";
        }
    }

    private static String singleParameter(HttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        return values != null && values.length == 1 && !values[0].isEmpty() ? values[0] : null;
    }

    private static ResponseEntity.BodyBuilder noStore() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Referrer-Policy", "no-referrer");
    }

    private static ResponseEntity.BodyBuilder redirect(String target) {
        return ResponseEntity.status(HttpStatus.SEE_OTHER).cacheControl(CacheControl.noStore())
                .header("Referrer-Policy", "no-referrer").header(HttpHeaders.LOCATION, target);
    }

    private record GatewayPostForm(@Schema(name = "assertion", requiredMode = Schema.RequiredMode.REQUIRED) String assertion,
                                @Schema(name = "state", requiredMode = Schema.RequiredMode.REQUIRED) String state) {
        @Override public String toString() { return "GatewayPostForm[redacted]"; }
    }
}
