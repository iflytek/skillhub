package com.iflytek.skillhub.controller;

import com.iflytek.skillhub.auth.connection.cas.CasAccessProperties;
import com.iflytek.skillhub.auth.connection.cas.CasProtocolException;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.EnterpriseCasAuthDtos.PrepareCasSelfLinkRequest;
import com.iflytek.skillhub.dto.EnterpriseCasAuthDtos.PrepareCasSelfLinkResponse;
import com.iflytek.skillhub.ratelimit.RateLimit;
import com.iflytek.skillhub.service.EnterpriseCasAuthService;
import com.iflytek.skillhub.service.EnterpriseCasAuthService.CasSelfLinkOption;
import com.iflytek.skillhub.service.EnterpriseCasAuthService.StartResult;
import com.iflytek.skillhub.service.EnterpriseLoginConfirmationStore;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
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
public class EnterpriseCasAuthController extends BaseApiController {
    static final String CAS_CONFIRMATION_BINDING = "SKILLHUB_CAS_CONFIRMATION";
    private static final String CAS_STATE_BINDING = "SKILLHUB_CAS_STATE_";
    private static final String CAS_PATH = "/api/v1/auth/enterprise/cas/{publicHandle}";
    private static final String LINK_PATH = "/api/v1/organizations/{organizationId}/cas-self-link";
    private static final String CONFIRMATION_PATH = "/api/v1/auth/enterprise/confirmation/";
    private static final String LOGIN_ERROR = "/login?enterpriseError=unavailable";
    private static final String LINK_ERROR = "/dashboard/organizations?casLink=unavailable";

    private final EnterpriseCasAuthService cas;
    private final CasAccessProperties access;

    public EnterpriseCasAuthController(ApiResponseFactory responses, EnterpriseCasAuthService cas,
                                       CasAccessProperties access) {
        super(responses);
        this.cas = cas;
        this.access = access;
    }

    @GetMapping(CAS_PATH + "/start")
    @RateLimit(category = "auth-enterprise-cas-start", authenticated = 30, anonymous = 15, windowSeconds = 60)
    public ResponseEntity<Void> startEnterpriseCasLogin(@PathVariable String publicHandle,
                                                       @RequestParam(required = false) String returnTo) {
        String basePath = basePath();
        try {
            var started = cas.start(publicHandle, returnTo);
            return redirect(started.authorizationUri().toString())
                    .header(HttpHeaders.SET_COOKIE, stateCookie(started)).build();
        } catch (RuntimeException rejected) {
            return redirect(basePath + LOGIN_ERROR).build();
        }
    }

    @GetMapping(CAS_PATH + "/callback")
    public ResponseEntity<Void> enterpriseCasCallback(@PathVariable String publicHandle, HttpServletRequest request) {
        String basePath = basePath();
        String state = singleParameter(request, "state");
        if (!EnterpriseLoginConfirmationStore.isCasToken(state)) {
            return redirect(basePath + LOGIN_ERROR).build();
        }
        String failurePath = EnterpriseLoginConfirmationStore.isCasSelfLink(state) ? LINK_ERROR : LOGIN_ERROR;
        try {
            String ticket = singleParameter(request, "ticket");
            String binding = singleCookie(request, CAS_STATE_BINDING + state);
            if (request.getParameterMap().size() != 2 || ticket == null || binding == null) {
                return redirect(basePath + failurePath).build();
            }
            var result = cas.callback(publicHandle, state, ticket, binding, request);
            var confirmation = result.confirmation();
            URI callbackUri = result.callbackUri();
            return redirect(basePath + "/login/organization-confirmation?attempt=" + confirmation.attempt())
                    .header(HttpHeaders.SET_COOKIE,
                            bindingCookie(CAS_STATE_BINDING + state, "", callbackUri.getRawPath(),
                                    Duration.ZERO, secure(callbackUri)),
                            bindingCookie(CAS_CONFIRMATION_BINDING, confirmation.binding(),
                                    basePath + CONFIRMATION_PATH + confirmation.attempt(),
                                    EnterpriseLoginConfirmationStore.LIFETIME, secure(callbackUri)))
                    .build();
        } catch (RuntimeException rejected) {
            return redirect(basePath + failurePath).build();
        }
    }

    @GetMapping(LINK_PATH + "/options")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<List<CasSelfLinkOption>>> getCasSelfLinkOptions(
            @PathVariable String organizationId, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ok("response.success.read", cas.linkOptions(organizationId, request)));
    }

    @PostMapping(value = LINK_PATH + "/{connectionId}/prepare", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("isAuthenticated()")
    @RateLimit(category = "auth-enterprise-cas-self-link", authenticated = 10, anonymous = 5, windowSeconds = 60)
    public ResponseEntity<ApiResponse<PrepareCasSelfLinkResponse>> prepareCasSelfLink(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @Valid @RequestBody PrepareCasSelfLinkRequest body, HttpServletRequest request) {
        var started = cas.prepareLink(organizationId, connectionId, body.currentPassword(), request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, stateCookie(started))
                .body(ok("response.success", new PrepareCasSelfLinkResponse(started.authorizationUri().toString())));
    }

    private String basePath() {
        try {
            return access.callbackBasePath();
        } catch (CasProtocolException invalid) {
            return "";
        }
    }

    static String singleCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        String value = null;
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (name.equals(cookie.getName())) {
                    if (value != null) {
                        return null;
                    }
                    value = cookie.getValue();
                }
            }
        }
        return value;
    }

    private static String singleParameter(HttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        return values != null && values.length == 1 ? values[0] : null;
    }

    private static ResponseEntity.BodyBuilder redirect(String target) {
        return ResponseEntity.status(HttpStatus.FOUND).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.LOCATION, target).header("Referrer-Policy", "no-referrer");
    }

    private static String stateCookie(StartResult started) {
        return bindingCookie(CAS_STATE_BINDING + started.browserProof().attempt(), started.browserProof().binding(),
                started.callbackUri().getRawPath(), EnterpriseLoginConfirmationStore.LIFETIME, secure(started.callbackUri()));
    }

    static String bindingCookie(String name, String value, String path, Duration lifetime, boolean secure) {
        return ResponseCookie.from(name, value).path(path).httpOnly(true).secure(secure).sameSite("Lax")
                .maxAge(lifetime).build().toString();
    }

    private static boolean secure(URI uri) {
        return "https".equalsIgnoreCase(uri.getScheme());
    }
}
