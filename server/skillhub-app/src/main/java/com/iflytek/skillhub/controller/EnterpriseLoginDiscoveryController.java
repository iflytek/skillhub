package com.iflytek.skillhub.controller;

import com.iflytek.skillhub.auth.connection.cas.CasAccessProperties;
import com.iflytek.skillhub.auth.federation.config.EnterpriseIdentityRolloutProperties;
import com.iflytek.skillhub.auth.exception.AuthFlowException;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.EnterpriseLoginConfirmationActionResponse;
import com.iflytek.skillhub.dto.EnterpriseLoginConfirmationResponse;
import com.iflytek.skillhub.dto.EnterpriseLoginConfirmationResponse.Protocol;
import com.iflytek.skillhub.dto.EnterpriseLoginDiscoveryRequest;
import com.iflytek.skillhub.dto.EnterpriseLoginDiscoveryResponse;
import com.iflytek.skillhub.ratelimit.EnterpriseDiscoveryRateLimit;
import com.iflytek.skillhub.service.EnterpriseCasAuthService;
import com.iflytek.skillhub.service.EnterpriseLoginCallbackService;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore;
import com.iflytek.skillhub.service.EnterpriseLoginDiscoveryService;
import com.iflytek.skillhub.service.EnterpriseLoginStartService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class EnterpriseLoginDiscoveryController extends BaseApiController {
    private static final String AUTH_PATH = "/api/v1/auth/enterprise/";
    private static final String AUTHORIZATION_BINDING = "SKILLHUB_ENT_BINDING";
    private static final String CONFIRMATION_BINDING = "__Secure-SKILLHUB_ENT_CONFIRMATION";
    private static final String LOGIN_ERROR = "/login?enterpriseError=unavailable";

    private final EnterpriseLoginDiscoveryService discovery;
    private final EnterpriseDiscoveryRateLimit discoveryRateLimit;
    private final EnterpriseLoginStartService start;
    private final EnterpriseLoginCallbackService callback;
    private final EnterpriseIdentityRolloutProperties rollout;
    private final EnterpriseCasAuthService cas;
    private final CasAccessProperties casAccess;

    public EnterpriseLoginDiscoveryController(
            ApiResponseFactory responseFactory,
            EnterpriseLoginDiscoveryService discovery,
            EnterpriseDiscoveryRateLimit discoveryRateLimit,
            EnterpriseLoginStartService start,
            EnterpriseLoginCallbackService callback,
            EnterpriseIdentityRolloutProperties rollout,
            EnterpriseCasAuthService cas,
            CasAccessProperties casAccess
    ) {
        super(responseFactory);
        this.discovery = discovery;
        this.discoveryRateLimit = discoveryRateLimit;
        this.start = start;
        this.callback = callback;
        this.rollout = rollout;
        this.cas = cas;
        this.casAccess = casAccess;
    }

    @PostMapping("/enterprise/discovery")
    public ApiResponse<EnterpriseLoginDiscoveryResponse> discover(
            @RequestBody EnterpriseLoginDiscoveryRequest request,
            HttpServletRequest httpRequest, HttpServletResponse response
    ) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        if (request.emailDomain() != null) {
            discoveryRateLimit.check(httpRequest, response);
        }
        if ((request.identifier() == null) == (request.emailDomain() == null)
                || (request.identifier() != null && request.identifier().isBlank())
                || (request.emailDomain() != null && request.emailDomain().isBlank())) {
            throw new AuthFlowException(HttpStatus.BAD_REQUEST, "error.badRequest");
        }
        return ok("response.success.read", discovery.discover(request.identifier(), request.emailDomain(), request.returnTo()));
    }

    @GetMapping("/enterprise/{publicHandle}/start")
    public ResponseEntity<Void> start(
            @PathVariable String publicHandle,
            @RequestParam(required = false) String returnTo,
            @RequestParam(defaultValue = "false") boolean reauthenticate
    ) {
        String basePath = "";
        try {
            basePath = rollout.callbackBasePath();
            var result = start.start(publicHandle, returnTo, reauthenticate);
            return redirect(result.authorizationUri().toString())
                    .header(HttpHeaders.SET_COOKIE, authorizationBindingCookie(basePath, publicHandle, result.browserBinding())).build();
        } catch (RuntimeException rejected) {
            return failedRedirect(basePath, publicHandle);
        }
    }

    @GetMapping("/enterprise/{publicHandle}/callback")
    public ResponseEntity<Void> callback(
            @PathVariable String publicHandle,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String code,
            @CookieValue(name = AUTHORIZATION_BINDING, required = false) String binding,
            HttpServletRequest request
    ) {
        String basePath = "";
        try {
            basePath = rollout.callbackBasePath();
            var ticket = callback.prepare(publicHandle, state, code, binding, request);
            return redirect(basePath + "/login/organization-confirmation?attempt=" + ticket.attempt())
                    .header(HttpHeaders.SET_COOKIE,
                            clearAuthorizationBinding(basePath, publicHandle),
                            bindingCookie(CONFIRMATION_BINDING, ticket.binding(),
                                    confirmationPath(basePath, ticket.attempt()), EnterpriseLoginConfirmationStore.LIFETIME))
                    .build();
        } catch (EnterpriseLoginCallbackService.SelfLinkCallbackRejected rejected) {
            return redirect(basePath + "/dashboard/organizations?oidcLink=unavailable")
                    .header(HttpHeaders.SET_COOKIE, clearAuthorizationBinding(basePath, publicHandle)).build();
        } catch (RuntimeException rejected) {
            return failedRedirect(basePath, publicHandle);
        }
    }

    @GetMapping("/enterprise/confirmation/{attempt}")
    public ResponseEntity<ApiResponse<EnterpriseLoginConfirmationResponse>> enterpriseLoginConfirmation(
            @PathVariable String attempt,
            @CookieValue(name = CONFIRMATION_BINDING, required = false) String binding,
            HttpServletRequest request
    ) {
        EnterpriseLoginConfirmationResponse response;
        if (EnterpriseLoginConfirmationStore.isCasToken(attempt)) {
            var confirmation = cas.confirmation(attempt, casBinding(request), request);
            response = new EnterpriseLoginConfirmationResponse(confirmation.organizationName(),
                    confirmation.accountName(), confirmation.linking(), Protocol.CAS, confirmation.platformAccountName());
        } else {
            var confirmation = callback.confirmation(attempt, binding, request);
            response = new EnterpriseLoginConfirmationResponse(confirmation.organizationName(),
                    confirmation.accountName(), confirmation.linking(), Protocol.OIDC, null);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Referrer-Policy", "no-referrer")
                .body(ok("response.success.read", response));
    }

    @PostMapping("/enterprise/confirmation/{attempt}/continue")
    public ResponseEntity<ApiResponse<EnterpriseLoginConfirmationActionResponse>> continueEnterpriseLogin(
            @PathVariable String attempt,
            @CookieValue(name = CONFIRMATION_BINDING, required = false) String binding,
            HttpServletRequest request
    ) {
        if (EnterpriseLoginConfirmationStore.isCasToken(attempt)) {
            return casActionResponse(attempt, cas.confirm(attempt, casBinding(request), request));
        }
        String cookiePath = confirmationPath(rollout.callbackBasePath(), attempt);
        return actionResponse(cookiePath, callback.confirm(attempt, binding, request));
    }

    @PostMapping("/enterprise/confirmation/{attempt}/switch-account")
    public ResponseEntity<ApiResponse<EnterpriseLoginConfirmationActionResponse>> switchEnterpriseLoginAccount(
            @PathVariable String attempt,
            @CookieValue(name = CONFIRMATION_BINDING, required = false) String binding,
            HttpServletRequest request
    ) {
        if (EnterpriseLoginConfirmationStore.isCasToken(attempt)) {
            return casActionResponse(attempt, cas.cancel(attempt, casBinding(request), request));
        }
        String cookiePath = confirmationPath(rollout.callbackBasePath(), attempt);
        return actionResponse(cookiePath, callback.switchAccount(attempt, binding, request));
    }

    @PostMapping("/enterprise/confirmation/{attempt}/cancel")
    public ResponseEntity<ApiResponse<EnterpriseLoginConfirmationActionResponse>> cancelEnterpriseLogin(
            @PathVariable String attempt,
            @CookieValue(name = CONFIRMATION_BINDING, required = false) String binding,
            HttpServletRequest request
    ) {
        if (EnterpriseLoginConfirmationStore.isCasToken(attempt)) {
            return casActionResponse(attempt, cas.cancel(attempt, casBinding(request), request));
        }
        String cookiePath = confirmationPath(rollout.callbackBasePath(), attempt);
        return actionResponse(cookiePath, callback.cancel(attempt, binding, request));
    }

    private static String casBinding(HttpServletRequest request) {
        return EnterpriseCasAuthController.singleCookie(request, EnterpriseCasAuthController.CAS_CONFIRMATION_BINDING);
    }

    private ResponseEntity<ApiResponse<EnterpriseLoginConfirmationActionResponse>> casActionResponse(
            String attempt, String redirectTo
    ) {
        String cookiePath = confirmationPath(casAccess.callbackBasePath(), attempt);
        // The same path expires either a Secure HTTPS cookie or the explicitly enabled loopback cookie.
        String cookie = EnterpriseCasAuthController.bindingCookie(EnterpriseCasAuthController.CAS_CONFIRMATION_BINDING,
                "", cookiePath, Duration.ZERO, false);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Referrer-Policy", "no-referrer")
                .header(HttpHeaders.SET_COOKIE, cookie)
                .body(ok("response.success", new EnterpriseLoginConfirmationActionResponse(redirectTo)));
    }

    private ResponseEntity<ApiResponse<EnterpriseLoginConfirmationActionResponse>> actionResponse(
            String cookiePath, String redirectTo
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, bindingCookie(CONFIRMATION_BINDING, "", cookiePath, Duration.ZERO))
                .body(ok("response.success", new EnterpriseLoginConfirmationActionResponse(redirectTo)));
    }

    private static String confirmationPath(String basePath, String attempt) {
        return basePath + AUTH_PATH + "confirmation/" + attempt;
    }

    private static ResponseEntity<Void> failedRedirect(String basePath, String publicHandle) {
        return redirect(basePath + LOGIN_ERROR)
                .header(HttpHeaders.SET_COOKIE, clearAuthorizationBinding(basePath, publicHandle)).build();
    }

    private static ResponseEntity.BodyBuilder redirect(String target) {
        return ResponseEntity.status(HttpStatus.FOUND).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.LOCATION, target).header("Referrer-Policy", "no-referrer");
    }

    static String authorizationBindingCookie(String basePath, String publicHandle, String value) {
        return bindingCookie(AUTHORIZATION_BINDING, value, basePath + AUTH_PATH + publicHandle, Duration.ofMinutes(5));
    }

    private static String clearAuthorizationBinding(String basePath, String publicHandle) {
        return bindingCookie(AUTHORIZATION_BINDING, "", basePath + AUTH_PATH + publicHandle, Duration.ZERO);
    }

    private static String bindingCookie(String name, String value, String path, Duration lifetime) {
        return ResponseCookie.from(name, value).path(path).httpOnly(true).secure(true).sameSite("Lax")
                .maxAge(lifetime).build().toString();
    }
}
