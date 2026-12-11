package com.iflytek.skillhub.controller;

import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.EnterpriseLdapAuthDtos.LinkAttemptRequest;
import com.iflytek.skillhub.dto.EnterpriseLdapAuthDtos.LoginRequest;
import com.iflytek.skillhub.dto.EnterpriseLdapAuthDtos.LoginResponse;
import com.iflytek.skillhub.dto.EnterpriseLdapAuthDtos.PrepareLinkRequest;
import com.iflytek.skillhub.ratelimit.ClientIpResolver;
import com.iflytek.skillhub.ratelimit.RateLimit;
import com.iflytek.skillhub.service.EnterpriseLdapAuthService;
import com.iflytek.skillhub.service.SkillWebUrls;
import com.iflytek.skillhub.service.EnterpriseLdapAuthService.LinkOption;
import com.iflytek.skillhub.service.EnterpriseLdapAuthService.PreparedLink;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class EnterpriseLdapAuthController extends BaseApiController {
    private static final String LINK_PATH = "/api/v1/organizations/{organizationId}/login-connections/{connectionId}/ldap-link";
    private final EnterpriseLdapAuthService auth;
    private final ClientIpResolver clientIp;
    private final SkillWebUrls webUrls;

    public EnterpriseLdapAuthController(ApiResponseFactory responses, EnterpriseLdapAuthService auth,
                                        ClientIpResolver clientIp, SkillWebUrls webUrls) {
        super(responses);
        this.auth = auth;
        this.clientIp = clientIp;
        this.webUrls = webUrls;
    }

    @PostMapping(value = "/api/v1/auth/enterprise/ldap/{publicHandle}/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    @RateLimit(category = "auth-enterprise-ldap-login", authenticated = 20, anonymous = 10, windowSeconds = 60)
    public ResponseEntity<ApiResponse<LoginResponse>> loginWithLdap(@PathVariable String publicHandle,
                                                                    @Valid @RequestBody LoginRequest body,
                                                                    HttpServletRequest request) {
        requireSameOrigin(request);
        var result = auth.login(publicHandle, body.username(), body.password(), body.returnTo(),
                clientIp.resolve(request), request);
        return success(new LoginResponse(result));
    }

    @GetMapping("/api/v1/organizations/{organizationId}/ldap-link-options")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<List<LinkOption>>> getLdapLinkOptions(@PathVariable String organizationId,
                                                                           HttpServletRequest request) {
        return success(auth.linkOptions(organizationId, request));
    }

    @PostMapping(value = LINK_PATH + "/prepare", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("isAuthenticated()")
    @RateLimit(category = "auth-enterprise-ldap-link", authenticated = 10, anonymous = 5, windowSeconds = 60)
    public ResponseEntity<ApiResponse<PreparedLink>> prepareLdapLink(@PathVariable String organizationId,
                                                                    @PathVariable String connectionId,
                                                                    @Valid @RequestBody PrepareLinkRequest body,
                                                                    HttpServletRequest request) {
        requireSameOrigin(request);
        return success(auth.prepareLink(organizationId, connectionId, body.username(), body.password(),
                body.currentPassword(), clientIp.resolve(request), request));
    }

    @PostMapping(value = LINK_PATH + "/confirm", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Void>> confirmLdapLink(@PathVariable String organizationId,
                                                            @PathVariable String connectionId,
                                                            @Valid @RequestBody LinkAttemptRequest body,
                                                            HttpServletRequest request) {
        requireSameOrigin(request);
        auth.confirmLink(organizationId, connectionId, body.attempt(), request);
        return success(null);
    }

    @PostMapping(value = LINK_PATH + "/cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Void>> cancelLdapLink(@PathVariable String organizationId,
                                                           @PathVariable String connectionId,
                                                           @Valid @RequestBody LinkAttemptRequest body,
                                                           HttpServletRequest request) {
        requireSameOrigin(request);
        auth.cancelLink(organizationId, connectionId, body.attempt(), request);
        return success(null);
    }

    private <T> ResponseEntity<ApiResponse<T>> success(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ok("response.success", data));
    }

    private void requireSameOrigin(HttpServletRequest request) {
        String fetchSite = request.getHeader("Sec-Fetch-Site");
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (request.getHeader(HttpHeaders.AUTHORIZATION) != null
                || (fetchSite != null && !"same-origin".equals(fetchSite))
                || (origin != null && !matchesOrigin(request, origin) && !webUrls.matchesOrigin(origin))) {
            throw new DomainForbiddenException("error.auth.required");
        }
    }

    private static boolean matchesOrigin(HttpServletRequest request, String value) {
        try {
            URI origin = URI.create(value);
            int effectivePort = origin.getPort() != -1 ? origin.getPort()
                    : "https".equalsIgnoreCase(origin.getScheme()) ? 443 : 80;
            return origin.getRawUserInfo() == null && "".equals(origin.getRawPath())
                    && origin.getRawQuery() == null && origin.getRawFragment() == null
                    && request.getScheme().equalsIgnoreCase(origin.getScheme())
                    && request.getServerName().equalsIgnoreCase(origin.getHost())
                    && request.getServerPort() == effectivePort;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
