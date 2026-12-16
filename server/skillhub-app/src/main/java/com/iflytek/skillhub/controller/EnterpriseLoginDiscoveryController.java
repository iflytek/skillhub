package com.iflytek.skillhub.controller;

import com.iflytek.skillhub.auth.connection.workplace.Workplace;
import com.iflytek.skillhub.service.WorkplaceLoginService;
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
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.ratelimit.EnterpriseDiscoveryRateLimit;
import com.iflytek.skillhub.service.DingTalkLoginCallbackService;
import com.iflytek.skillhub.service.DingTalkLoginStartService;
import com.iflytek.skillhub.service.DingTalkSelfLinkService;
import com.iflytek.skillhub.service.EnterpriseCasAuthService;
import com.iflytek.skillhub.service.EnterpriseLdapAuthService;
import com.iflytek.skillhub.service.EnterpriseLoginCallbackService;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore;
import com.iflytek.skillhub.service.EnterpriseLoginDiscoveryService;
import com.iflytek.skillhub.service.EnterpriseLoginStartService;
import com.iflytek.skillhub.service.EnterpriseSamlFlowService;
import com.iflytek.skillhub.service.EnterpriseGatewayFlowService;
import com.iflytek.skillhub.service.FeishuLoginCallbackService;
import com.iflytek.skillhub.service.FeishuLoginStartService;
import com.iflytek.skillhub.service.FeishuSelfLinkService;
import com.iflytek.skillhub.service.SamlOriginalAccountProofService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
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
    static final String PROOF_BINDING = "__Secure-" + "SKILLHUB_OIDC_PROOF_";
    private static final String WORKPLACE_BINDING = "__Secure-SKILLHUB_WORKPLACE_";
    private static final String LOGIN_ERROR = "/login?enterpriseError=unavailable";

    private final EnterpriseLoginDiscoveryService discovery;
    private final EnterpriseDiscoveryRateLimit discoveryRateLimit;
    private final EnterpriseLoginStartService start;
    private final EnterpriseLoginCallbackService callback;
    private final EnterpriseIdentityRolloutProperties rollout;
    private final EnterpriseCasAuthService cas;
    private final EnterpriseLdapAuthService ldap;
    private final CasAccessProperties casAccess;
    private final SamlOriginalAccountProofService originalProofs;
    private final EnterpriseSamlFlowService saml;
    private final EnterpriseGatewayFlowService gateway;
    private final FeishuLoginStartService feishuStart;
    private final FeishuLoginCallbackService feishuCallback;
    private final FeishuSelfLinkService feishuSelfLinks;
    private final WorkplaceLoginService workplace;
    private final DingTalkLoginStartService dingtalkStart;
    private final DingTalkLoginCallbackService dingtalkCallback;
    private final DingTalkSelfLinkService dingtalkSelfLinks;
    private final RequestIdAccessor requestIds;

    public EnterpriseLoginDiscoveryController(
            ApiResponseFactory responseFactory,
            EnterpriseLoginDiscoveryService discovery,
            EnterpriseDiscoveryRateLimit discoveryRateLimit,
            EnterpriseLoginStartService start,
            EnterpriseLoginCallbackService callback,
            EnterpriseIdentityRolloutProperties rollout,
            EnterpriseCasAuthService cas,
            EnterpriseLdapAuthService ldap,
            CasAccessProperties casAccess,
            SamlOriginalAccountProofService originalProofs,
            EnterpriseSamlFlowService saml,
            EnterpriseGatewayFlowService gateway,
            FeishuLoginStartService feishuStart,
            FeishuLoginCallbackService feishuCallback,
            FeishuSelfLinkService feishuSelfLinks, WorkplaceLoginService workplace,
            DingTalkLoginStartService dingtalkStart,
            DingTalkLoginCallbackService dingtalkCallback,
            DingTalkSelfLinkService dingtalkSelfLinks,
            RequestIdAccessor requestIds
    ) {
        super(responseFactory);
        this.discovery = discovery;
        this.discoveryRateLimit = discoveryRateLimit;
        this.start = start;
        this.callback = callback;
        this.rollout = rollout;
        this.cas = cas;
        this.ldap = ldap;
        this.casAccess = casAccess;
        this.originalProofs = originalProofs;
        this.saml = saml;
        this.gateway = gateway;
        this.feishuStart = feishuStart;
        this.feishuCallback = feishuCallback;
        this.feishuSelfLinks = feishuSelfLinks;
        this.workplace = workplace;
        this.dingtalkStart = dingtalkStart;
        this.dingtalkCallback = dingtalkCallback;
        this.dingtalkSelfLinks = dingtalkSelfLinks;
        this.requestIds = requestIds;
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
            if (dingtalkStart.supports(publicHandle)) {
                var dingtalk = dingtalkStart.start(publicHandle, returnTo);
                return redirect(dingtalk.authorizationUri().toString())
                        .header(HttpHeaders.SET_COOKIE,
                                authorizationBindingCookie(basePath, publicHandle, dingtalk.browserBinding())).build();
            }
            if (feishuStart.supports(publicHandle)) {
                var feishu = feishuStart.start(publicHandle, returnTo);
                return redirect(feishu.authorizationUri().toString())
                        .header(HttpHeaders.SET_COOKIE,
                                authorizationBindingCookie(basePath, publicHandle, feishu.browserBinding())).build();
            }
            var internal = workplace.start(publicHandle, returnTo);
            if (internal.isPresent()) {
                var started = internal.orElseThrow();
                return redirect(started.authorizationUri().toString())
                        .header(HttpHeaders.SET_COOKIE, workplaceCookie(basePath, started)).build();
            }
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
            @RequestParam(required = false) String authCode,
            @CookieValue(name = AUTHORIZATION_BINDING, required = false) String binding,
            @AuthenticationPrincipal com.iflytek.skillhub.auth.rbac.PlatformPrincipal principal,
            HttpServletRequest request
    ) {
        String basePath = "";
        if (code == null && authCode != null && !authCode.isBlank()) {
            code = authCode;
        }
        try {
            basePath = rollout.callbackBasePath();
            if (WorkplaceLoginService.isState(state)) {
                return workplaceCallback(publicHandle, state, basePath, request);
            }
            if (EnterpriseLoginStartService.isOriginalProofState(state)) {
                return completeOriginalProof(publicHandle, state, code, basePath, request);
            }
            if (DingTalkLoginStartService.isSelfLinkState(state)) {
                var ticket = dingtalkCallback.prepareSelfLink(publicHandle, state, code, binding, request);
                return redirect(basePath + "/login/organization-confirmation?attempt=" + ticket.attempt())
                        .header(HttpHeaders.SET_COOKIE,
                                clearAuthorizationBinding(basePath, publicHandle),
                                bindingCookie(CONFIRMATION_BINDING, ticket.binding(),
                                        confirmationPath(basePath, ticket.attempt()),
                                        EnterpriseLoginConfirmationStore.LIFETIME))
                        .build();
            }
            if (DingTalkLoginStartService.isTrialState(state)) {
                if (principal == null) {
                    return redirect(basePath + "/dashboard/organizations?dingtalkTrial=unavailable")
                            .header(HttpHeaders.SET_COOKIE, clearAuthorizationBinding(basePath, publicHandle)).build();
                }
                try {
                    var trial = dingtalkCallback.completeTrial(publicHandle, state, code, binding, principal.userId());
                    String target = trial.returnTo() + (trial.returnTo().contains("?") ? "&" : "?") + "dingtalkTrial=passed";
                    return redirect(target).header(HttpHeaders.SET_COOKIE,
                            clearAuthorizationBinding(basePath, publicHandle)).build();
                } catch (RuntimeException rejected) {
                    return redirect(basePath + "/dashboard/organizations?dingtalkTrial=unavailable")
                            .header(HttpHeaders.SET_COOKIE, clearAuthorizationBinding(basePath, publicHandle)).build();
                }
            }
            if (DingTalkLoginStartService.isDingtalkState(state)) {
                var ticket = dingtalkCallback.prepare(publicHandle, state, code, binding);
                return redirect(basePath + "/login/organization-confirmation?attempt=" + ticket.attempt())
                        .header(HttpHeaders.SET_COOKIE,
                                clearAuthorizationBinding(basePath, publicHandle),
                                bindingCookie(CONFIRMATION_BINDING, ticket.binding(),
                                        confirmationPath(basePath, ticket.attempt()),
                                        EnterpriseLoginConfirmationStore.LIFETIME))
                        .build();
            }
            if (FeishuLoginStartService.isSelfLinkState(state)) {
                var ticket = feishuCallback.prepareSelfLink(publicHandle, state, code, binding, request);
                return redirect(basePath + "/login/organization-confirmation?attempt=" + ticket.attempt())
                        .header(HttpHeaders.SET_COOKIE,
                                clearAuthorizationBinding(basePath, publicHandle),
                                bindingCookie(CONFIRMATION_BINDING, ticket.binding(),
                                        confirmationPath(basePath, ticket.attempt()),
                                        EnterpriseLoginConfirmationStore.LIFETIME))
                        .build();
            }
            if (FeishuLoginStartService.isTrialState(state)) {
                if (principal == null) {
                    return redirect(basePath + "/dashboard/organizations?feishuTrial=unavailable")
                            .header(HttpHeaders.SET_COOKIE, clearAuthorizationBinding(basePath, publicHandle)).build();
                }
                try {
                    var trial = feishuCallback.completeTrial(publicHandle, state, code, binding, principal.userId());
                    String target = trial.returnTo() + (trial.returnTo().contains("?") ? "&" : "?") + "feishuTrial=passed";
                    return redirect(target).header(HttpHeaders.SET_COOKIE,
                            clearAuthorizationBinding(basePath, publicHandle)).build();
                } catch (RuntimeException rejected) {
                    return redirect(basePath + "/dashboard/organizations?feishuTrial=unavailable")
                            .header(HttpHeaders.SET_COOKIE, clearAuthorizationBinding(basePath, publicHandle)).build();
                }
            }
            if (FeishuLoginStartService.isFeishuState(state)) {
                var ticket = feishuCallback.prepare(publicHandle, state, code, binding);
                return redirect(basePath + "/login/organization-confirmation?attempt=" + ticket.attempt())
                        .header(HttpHeaders.SET_COOKIE,
                                clearAuthorizationBinding(basePath, publicHandle),
                                bindingCookie(CONFIRMATION_BINDING, ticket.binding(),
                                        confirmationPath(basePath, ticket.attempt()),
                                        EnterpriseLoginConfirmationStore.LIFETIME))
                        .build();
            }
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

    private ResponseEntity<Void> workplaceCallback(String handle, String state, String basePath, HttpServletRequest request) {
        var provider = WorkplaceLoginService.provider(state);
        String name = WORKPLACE_BINDING + state;
        String clear = bindingCookie(name, "", basePath + AUTH_PATH + handle + "/callback", Duration.ZERO);
        try {
            String code = EnterpriseCasAuthController.singleParameter(request, "code");
            if (request.getParameterMap().containsKey("authCode")) {
                // DingTalk can return the same grant in both code and authCode.
                String authCode = EnterpriseCasAuthController.singleParameter(request, "authCode");
                boolean consistent = !request.getParameterMap().containsKey("code") || authCode != null && authCode.equals(code);
                code = provider == Workplace.DINGTALK && consistent ? authCode : null;
            }
            if (request.getParameter("error") != null || request.getParameter("errorCode") != null
                    || !state.equals(EnterpriseCasAuthController.singleParameter(request, "state"))) code = null;
            var result = workplace.callback(handle, state, code, EnterpriseCasAuthController.singleCookie(request, name), request);
            if (result.trialTarget() != null) {
                String target = result.trialTarget();
                return redirect(basePath + target + (target.contains("?") ? "&" : "?") + provider.key() + "Trial=passed")
                        .header(HttpHeaders.SET_COOKIE, clear).build();
            }
            var ticket = result.ticket();
            return redirect(basePath + "/login/organization-confirmation?attempt=" + ticket.attempt())
                    .header(HttpHeaders.SET_COOKIE, clear, bindingCookie(CONFIRMATION_BINDING, ticket.binding(),
                            confirmationPath(basePath, ticket.attempt()), EnterpriseLoginConfirmationStore.LIFETIME)).build();
        } catch (RuntimeException rejected) {
            String target = switch (state.charAt(1)) {
                case 't' -> "/dashboard/organizations?" + provider.key() + "Trial=unavailable";
                case 'b' -> "/dashboard/organizations?" + provider.key() + "Link=unavailable";
                default -> LOGIN_ERROR;
            };
            return redirect(basePath + target).header(HttpHeaders.SET_COOKIE, clear).build();
        }
    }

    public static String workplaceCookie(String basePath, WorkplaceLoginService.Start started) {
        return bindingCookie(WORKPLACE_BINDING + started.ticket().attempt(), started.ticket().binding(),
                basePath + AUTH_PATH + started.publicHandle() + "/callback", EnterpriseLoginConfirmationStore.LIFETIME);
    }

    private ResponseEntity<Void> completeOriginalProof(String handle, String state, String code, String basePath,
                                                        HttpServletRequest request) {
        String name = PROOF_BINDING + state;
        String clear = bindingCookie(name, "", basePath + AUTH_PATH + handle + "/callback", Duration.ZERO);
        String failure = "samlLink=unavailable";
        try {
            var proof = originalProofs.finishOidc(handle, state, code,
                    EnterpriseCasAuthController.singleCookie(request, name), request);
            if (feishuSelfLinks.isFeishuTarget(proof)) {
                var feishuHandle = feishuSelfLinks.publicHandle(proof);
                var started = feishuSelfLinks.startAfterOidcProof(proof, request);
                return redirect(started.authorizationUri().toString()).header(HttpHeaders.SET_COOKIE,
                        clear,
                        authorizationBindingCookie(basePath, feishuHandle, started.browserBinding())).build();
            }
            if (dingtalkSelfLinks.isDingTalkTarget(proof)) {
                failure = "dingtalkLink=unavailable";
                var dingtalkHandle = dingtalkSelfLinks.publicHandle(proof);
                var started = dingtalkSelfLinks.startAfterOidcProof(proof, request);
                return redirect(started.authorizationUri().toString()).header(HttpHeaders.SET_COOKIE,
                        clear,
                        authorizationBindingCookie(basePath, dingtalkHandle, started.browserBinding())).build();
            }
            var internal = workplace.afterOidc(proof, request);
            if (internal.isPresent()) {
                var next = internal.orElseThrow();
                return redirect(next.authorizationUri().toString()).header(HttpHeaders.SET_COOKIE, clear,
                        workplaceCookie(basePath, next)).build();
            }
            ResponseEntity<Void> redirect;
            if (gateway.isGatewayTarget(proof)) {
                failure = "gatewayLink=unavailable";
                var started = gateway.startProvenLink(proof.organizationId(), proof.targetConnectionId(),
                        proof.targetRevisionId(), proof, request);
                redirect = EnterpriseGatewayAuthController.redirectToGateway(started);
            } else {
                var started = saml.startProvenLink(proof.organizationId(), proof.targetConnectionId(),
                        proof.targetRevisionId(), proof, request);
                redirect = EnterpriseSamlAuthController.redirectToIdp(started);
            }
            return ResponseEntity.status(redirect.getStatusCode()).headers(headers -> {
                redirect.getHeaders().forEach(headers::addAll);
                headers.add(HttpHeaders.SET_COOKIE, clear);
            }).build();
        } catch (SamlOriginalAccountProofService.TargetProofRejected rejected) {
            return redirect(basePath + "/dashboard/organizations?" + rejected.provider() + "Link=unavailable")
                    .header(HttpHeaders.SET_COOKIE, clear).build();
        } catch (RuntimeException rejected) {
            return redirect(basePath + "/dashboard/organizations?" + failure).build();
        }
    }

    @GetMapping("/enterprise/confirmation/{attempt}")
    public ResponseEntity<ApiResponse<EnterpriseLoginConfirmationResponse>> enterpriseLoginConfirmation(
            @PathVariable String attempt,
            @CookieValue(name = CONFIRMATION_BINDING, required = false) String binding,
            HttpServletRequest request
    ) {
        EnterpriseLoginConfirmationResponse response;
        if (EnterpriseLoginConfirmationStore.isLdapToken(attempt)) {
            var confirmation = ldap.confirmation(attempt, request);
            response = new EnterpriseLoginConfirmationResponse(confirmation.organizationName(),
                    confirmation.accountName(), false, Protocol.LDAP, null, null);
        } else if (EnterpriseLoginConfirmationStore.isCasToken(attempt)) {
            var confirmation = cas.confirmation(attempt, casBinding(request), request);
            response = new EnterpriseLoginConfirmationResponse(confirmation.organizationName(),
                    confirmation.accountName(), confirmation.linking(), Protocol.CAS, confirmation.platformAccountName(), null);
        } else {
            var confirmation = callback.confirmation(attempt, binding, request);
            response = new EnterpriseLoginConfirmationResponse(confirmation.organizationName(),
                    confirmation.accountName(), confirmation.linking(), Protocol.valueOf(confirmation.protocol()), null,
                    confirmation.destination());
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
        if (EnterpriseLoginConfirmationStore.isLdapToken(attempt)) {
            return ldapActionResponse(ldap.confirm(attempt, request));
        }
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
        if (EnterpriseLoginConfirmationStore.isLdapToken(attempt)) {
            return ldapActionResponse(ldap.cancel(attempt, request));
        }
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
        if (EnterpriseLoginConfirmationStore.isLdapToken(attempt)) {
            return ldapActionResponse(ldap.cancel(attempt, request));
        }
        if (EnterpriseLoginConfirmationStore.isCasToken(attempt)) {
            return casActionResponse(attempt, cas.cancel(attempt, casBinding(request), request));
        }
        String cookiePath = confirmationPath(rollout.callbackBasePath(), attempt);
        return actionResponse(cookiePath, callback.cancel(attempt, binding, request));
    }

    private ResponseEntity<ApiResponse<EnterpriseLoginConfirmationActionResponse>> ldapActionResponse(String redirectTo) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Referrer-Policy", "no-referrer")
                .body(ok("response.success", new EnterpriseLoginConfirmationActionResponse(redirectTo)));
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

    private ResponseEntity<Void> failedRedirect(String basePath, String publicHandle) {
        String requestId = requestIds.current();
        String target = basePath + LOGIN_ERROR;
        if (requestId != null && !requestId.isBlank()) {
            target += "&enterpriseRequestId=" + URLEncoder.encode(requestId, StandardCharsets.UTF_8);
        }
        return redirect(target)
                .header(HttpHeaders.SET_COOKIE, clearAuthorizationBinding(basePath, publicHandle)).build();
    }

    private static ResponseEntity.BodyBuilder redirect(String target) {
        return ResponseEntity.status(HttpStatus.FOUND).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.LOCATION, target).header("Referrer-Policy", "no-referrer");
    }

    public static String authorizationBindingCookie(String basePath, String publicHandle, String value) {
        return bindingCookie(AUTHORIZATION_BINDING, value, basePath + AUTH_PATH + publicHandle, Duration.ofMinutes(5));
    }

    public static String originalProofCookie(String basePath, EnterpriseLoginStartService.StartResult result) {
        var transaction = result.transaction();
        return bindingCookie(PROOF_BINDING + transaction.state(), result.browserBinding(),
                basePath + AUTH_PATH + transaction.publicHandle() + "/callback", Duration.ofMinutes(5));
    }

    private static String clearAuthorizationBinding(String basePath, String publicHandle) {
        return bindingCookie(AUTHORIZATION_BINDING, "", basePath + AUTH_PATH + publicHandle, Duration.ZERO);
    }

    private static String bindingCookie(String name, String value, String path, Duration lifetime) {
        return ResponseCookie.from(name, value).path(path).httpOnly(true).secure(true).sameSite("Lax")
                .maxAge(lifetime).build().toString();
    }
}
