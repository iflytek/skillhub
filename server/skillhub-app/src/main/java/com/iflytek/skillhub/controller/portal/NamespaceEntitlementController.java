package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.EntitlementIndex;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.EntitlementMapping;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.EntitlementMappingRequest;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.EntitlementMappingUpdateRequest;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.EntitlementRun;
import com.iflytek.skillhub.service.organization.NamespaceEntitlementAppService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations/{organizationId}/namespace-entitlements")
@PreAuthorize("isAuthenticated()")
public class NamespaceEntitlementController extends BaseApiController {

    private final NamespaceEntitlementAppService service;

    public NamespaceEntitlementController(
            NamespaceEntitlementAppService service, ApiResponseFactory responses) {
        super(responses);
        this.service = service;
    }

    @GetMapping
    @Operation(
            operationId = "listOrganizationNamespaceEntitlements",
            summary = "List explicit Organization directory-group to Namespace entitlement mappings")
    public ApiResponse<EntitlementIndex> index(
            @PathVariable String organizationId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> namespaceRoles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read", service.index(
                organizationId, principal.userId(), namespaceRoles, platformRoles(principal)));
    }

    @PostMapping
    @Operation(
            operationId = "createOrganizationNamespaceEntitlement",
            summary = "Create an explicit directory-group to Namespace entitlement mapping")
    public ApiResponse<EntitlementMapping> create(
            @PathVariable String organizationId,
            @Valid @RequestBody EntitlementMappingRequest request,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> namespaceRoles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created", service.create(
                organizationId, principal.userId(), request, namespaceRoles, platformRoles(principal)));
    }

    @PutMapping("/{mappingId}")
    @Operation(
            operationId = "updateOrganizationNamespaceEntitlement",
            summary = "Update one explicit directory-group to Namespace entitlement mapping")
    public ApiResponse<EntitlementMapping> update(
            @PathVariable String organizationId,
            @PathVariable String mappingId,
            @Valid @RequestBody EntitlementMappingUpdateRequest request,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> namespaceRoles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated", service.update(
                organizationId, mappingId, principal.userId(), request,
                namespaceRoles, platformRoles(principal)));
    }

    @PostMapping("/{mappingId}/suspend")
    @Operation(
            operationId = "suspendOrganizationNamespaceEntitlement",
            summary = "Suspend one Namespace entitlement mapping without deleting its grants or history")
    public ApiResponse<EntitlementMapping> suspend(
            @PathVariable String organizationId,
            @PathVariable String mappingId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> namespaceRoles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated",
                service.suspend(organizationId, mappingId, principal.userId(),
                        namespaceRoles, platformRoles(principal)));
    }

    @DeleteMapping("/{mappingId}")
    @Operation(
            operationId = "removeOrganizationNamespaceEntitlement",
            summary = "Archive one Namespace entitlement mapping and revoke its source-owned grants")
    public ApiResponse<EntitlementMapping> archive(
            @PathVariable String organizationId,
            @PathVariable String mappingId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> namespaceRoles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.deleted",
                service.archive(organizationId, mappingId, principal.userId(),
                        namespaceRoles, platformRoles(principal)));
    }

    @PostMapping("/{mappingId}/resume")
    @Operation(
            operationId = "resumeOrganizationNamespaceEntitlement",
            summary = "Resume one suspended Namespace entitlement mapping")
    public ApiResponse<EntitlementMapping> resume(
            @PathVariable String organizationId,
            @PathVariable String mappingId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> namespaceRoles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated", service.resume(
                organizationId, mappingId, principal.userId(), namespaceRoles, platformRoles(principal)));
    }

    @PostMapping("/{mappingId}/preview")
    @Operation(
            operationId = "previewOrganizationNamespaceEntitlement",
            summary = "Preview the exact grant changes for one Namespace entitlement mapping")
    public ApiResponse<EntitlementRun> preview(
            @PathVariable String organizationId,
            @PathVariable String mappingId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> namespaceRoles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created", service.preview(
                organizationId, mappingId, principal.userId(), namespaceRoles, platformRoles(principal)));
    }

    @PostMapping("/{mappingId}/runs/{runId}/apply")
    @Operation(
            operationId = "applyOrganizationNamespaceEntitlement",
            summary = "Apply one current Namespace entitlement preview")
    public ApiResponse<EntitlementRun> apply(
            @PathVariable String organizationId,
            @PathVariable String mappingId,
            @PathVariable String runId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> namespaceRoles,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated", service.apply(
                organizationId, mappingId, runId, principal.userId(),
                namespaceRoles, platformRoles(principal)));
    }

    @GetMapping("/{mappingId}/runs")
    @Operation(
            operationId = "listOrganizationNamespaceEntitlementRuns",
            summary = "List the preview, apply and conflict history for one entitlement mapping")
    public ApiResponse<List<EntitlementRun>> history(
            @PathVariable String organizationId,
            @PathVariable String mappingId,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read",
                service.history(
                        organizationId, mappingId, principal.userId(),
                        platformRoles(principal)));
    }

    private Set<String> platformRoles(PlatformPrincipal principal) {
        return principal != null && principal.platformRoles() != null
                ? principal.platformRoles()
                : Set.of();
    }
}
