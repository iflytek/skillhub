package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.OrganizationDirectoryEmployeeAccessResponse;
import com.iflytek.skillhub.service.OrganizationDirectoryEmployeeAccessAppService;
import io.swagger.v3.oas.annotations.Operation;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations/{organizationId}/directory-employees/{membershipId}/access")
@PreAuthorize("isAuthenticated()")
public class OrganizationDirectoryEmployeeAccessController extends BaseApiController {
    private final OrganizationDirectoryEmployeeAccessAppService access;

    public OrganizationDirectoryEmployeeAccessController(
            OrganizationDirectoryEmployeeAccessAppService access, ApiResponseFactory responses) {
        super(responses);
        this.access = access;
    }

    @GetMapping
    @Operation(operationId = "getOrganizationDirectoryEmployeeAccess", summary = "Read visible directory employee access")
    public ApiResponse<OrganizationDirectoryEmployeeAccessResponse> getOrganizationDirectoryEmployeeAccess(
            @PathVariable String organizationId,
            @PathVariable String membershipId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> namespaceRoles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read", access.get(organizationId, membershipId, principal.userId(),
                namespaceRoles == null ? Map.of() : namespaceRoles, principal.platformRoles()));
    }
}
