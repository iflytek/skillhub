package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.ConfirmedConnectionActionRequest;
import com.iflytek.skillhub.dto.LdapBindingResponse;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.service.LdapBindingManagementService;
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
@RequestMapping("/api/v1/organizations/{organizationId}/login-connections/{connectionId}/ldap-bindings")
@PreAuthorize("isAuthenticated()")
public class LdapBindingManagementController extends BaseApiController {
    private final LdapBindingManagementService bindings;

    public LdapBindingManagementController(LdapBindingManagementService bindings, ApiResponseFactory responses) {
        super(responses);
        this.bindings = bindings;
    }

    @GetMapping
    public ApiResponse<PageResponse<LdapBindingResponse>> listLdapBindings(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read", bindings.list(organizationId, connectionId, principal.userId(), page, size));
    }

    @PostMapping("/{bindingId}/revoke")
    public ApiResponse<Void> revokeLdapBinding(@PathVariable String organizationId, @PathVariable String connectionId,
            @PathVariable String bindingId, @Valid @RequestBody ConfirmedConnectionActionRequest confirmation,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        bindings.revoke(organizationId, connectionId, bindingId, principal.userId());
        return ok("response.success.updated", null);
    }
}
