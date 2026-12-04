package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.OrganizationDirectoryEmployeeResponse;
import com.iflytek.skillhub.dto.OrganizationDirectoryEmployeeSummary;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.service.OrganizationDirectoryEmployeeAppService;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations/{organizationId}/directory-employees")
@PreAuthorize("isAuthenticated()")
public class OrganizationDirectoryEmployeeController extends BaseApiController {
    private final OrganizationDirectoryEmployeeAppService employees;

    public OrganizationDirectoryEmployeeController(
            OrganizationDirectoryEmployeeAppService employees, ApiResponseFactory responses
    ) {
        super(responses);
        this.employees = employees;
    }

    @GetMapping
    @Operation(operationId = "listOrganizationDirectoryEmployees", summary = "List organization directory employees")
    public ApiResponse<PageResponse<OrganizationDirectoryEmployeeSummary>> listOrganizationDirectoryEmployees(
            @PathVariable String organizationId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String q,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read", employees.list(organizationId, principal.userId(), page, size, q));
    }

    @GetMapping("/{membershipId}")
    @Operation(operationId = "getOrganizationDirectoryEmployee", summary = "Read an organization directory employee")
    public ApiResponse<OrganizationDirectoryEmployeeResponse> getOrganizationDirectoryEmployee(
            @PathVariable String organizationId,
            @PathVariable String membershipId,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read", employees.get(organizationId, membershipId, principal.userId()));
    }
}
