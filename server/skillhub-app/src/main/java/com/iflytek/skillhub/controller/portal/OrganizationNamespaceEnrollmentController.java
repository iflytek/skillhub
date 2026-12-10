package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.*;
import com.iflytek.skillhub.service.NamespaceEnrollmentBackfillService;
import com.iflytek.skillhub.service.NamespaceEnrollmentPolicyService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.UUID;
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
@RequestMapping("/api/v1/organizations/{organizationId}/namespace-enrollment")
@PreAuthorize("isAuthenticated()")
public class OrganizationNamespaceEnrollmentController extends BaseApiController {
    private final NamespaceEnrollmentPolicyService policies;
    private final NamespaceEnrollmentBackfillService backfill;

    public OrganizationNamespaceEnrollmentController(NamespaceEnrollmentPolicyService policies, NamespaceEnrollmentBackfillService backfill,
            ApiResponseFactory responses) {
        super(responses);
        this.policies = policies;
        this.backfill = backfill;
    }

    @GetMapping("/policies")
    @Operation(operationId = "orgNamespaceEnrollmentListPolicies")
    public ApiResponse<NamespaceEnrollmentPolicyListResponse> listPolicies(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.list(organizationId, principal.userId()));
    }

    @PostMapping("/policies")
    @Operation(operationId = "orgNamespaceEnrollmentCreatePolicy")
    public ApiResponse<NamespaceEnrollmentPolicyResponse> createPolicy(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @Valid @RequestBody NamespaceEnrollmentCreatePolicyRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.create(organizationId, principal.userId(), request));
    }

    @GetMapping("/targets")
    @Operation(operationId = "orgNamespaceEnrollmentSearchTargets")
    public ApiResponse<NamespaceEnrollmentTargetPageResponse> searchTargets(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @RequestParam(required = false) @Size(max = 128) String q,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.searchTargets(organizationId, principal.userId(), q, page, size));
    }

    @GetMapping("/targets/{namespaceSlug}/member-access")
    @Operation(operationId = "orgNamespaceEnrollmentGetMemberAccess")
    public ApiResponse<NamespaceEnrollmentMemberAccessResponse> getMemberAccess(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable String namespaceSlug,
        @RequestParam @NotBlank @Size(max = 128) String userId,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.memberAccess(organizationId, principal.userId(), namespaceSlug, userId));
    }

    @GetMapping("/policies/{policyId}")
    @Operation(operationId = "orgNamespaceEnrollmentGetPolicy")
    public ApiResponse<NamespaceEnrollmentPolicyResponse> getPolicy(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.get(organizationId, principal.userId(), policyId));
    }

    @PostMapping("/policies/{policyId}/enable")
    @Operation(operationId = "orgNamespaceEnrollmentEnablePolicy")
    public ApiResponse<NamespaceEnrollmentPolicyResponse> enablePolicy(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @Valid @RequestBody NamespaceEnrollmentVersionRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.enable(organizationId, principal.userId(), policyId, request.version()));
    }

    @PostMapping("/policies/{policyId}/pause")
    @Operation(operationId = "orgNamespaceEnrollmentPausePolicy")
    public ApiResponse<NamespaceEnrollmentPolicyResponse> pausePolicy(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @Valid @RequestBody NamespaceEnrollmentVersionRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.pause(organizationId, principal.userId(), policyId, request.version()));
    }

    @PostMapping("/policies/{policyId}/impact-preview")
    @Operation(operationId = "orgNamespaceEnrollmentPreviewImpact")
    public ApiResponse<NamespaceEnrollmentImpactResponse> previewImpact(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @Valid @RequestBody NamespaceEnrollmentImpactRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.previewImpact(organizationId, principal.userId(), policyId, request));
    }

    @PostMapping("/policies/{policyId}/impact-confirm")
    @Operation(operationId = "orgNamespaceEnrollmentApplyImpact")
    public ApiResponse<NamespaceEnrollmentPolicyResponse> applyImpact(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @Valid @RequestBody NamespaceEnrollmentImpactConfirmRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.applyImpact(organizationId, principal.userId(), policyId, request));
    }

    @PostMapping("/policies/{policyId}/backfill/previews")
    @Operation(operationId = "orgNamespaceEnrollmentCreateBackfillPreview")
    public ApiResponse<NamespaceEnrollmentBackfillPreviewResponse> createBackfillPreview(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @Valid @RequestBody NamespaceEnrollmentBackfillPreviewRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", backfill.createPreview(organizationId, principal.userId(), policyId, request));
    }

    @GetMapping("/policies/{policyId}/backfill/previews/{previewId}")
    @Operation(operationId = "orgNamespaceEnrollmentGetBackfillPreview")
    public ApiResponse<NamespaceEnrollmentBackfillPreviewResponse> getBackfillPreview(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @PathVariable UUID previewId,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", backfill.getPreview(organizationId, principal.userId(), policyId, previewId, page, size));
    }

    @PostMapping("/policies/{policyId}/backfill/previews/{previewId}/confirm")
    @Operation(operationId = "orgNamespaceEnrollmentConfirmBackfill")
    public ApiResponse<NamespaceEnrollmentBackfillRunResponse> confirmBackfill(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @PathVariable UUID previewId,
        @Valid @RequestBody NamespaceEnrollmentBackfillConfirmRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", backfill.confirm(organizationId, principal.userId(), policyId, previewId, request));
    }

    @GetMapping("/policies/{policyId}/backfill/runs")
    @Operation(operationId = "orgNamespaceEnrollmentListBackfillRuns")
    public ApiResponse<NamespaceEnrollmentRunPageResponse> listBackfillRuns(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", backfill.listRuns(organizationId, principal.userId(), policyId, page, size));
    }

    @GetMapping("/policies/{policyId}/backfill/runs/{runId}")
    @Operation(operationId = "orgNamespaceEnrollmentGetBackfillRun")
    public ApiResponse<NamespaceEnrollmentBackfillRunResponse> getBackfillRun(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @PathVariable @Positive long runId,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", backfill.getRun(organizationId, principal.userId(), policyId, runId, page, size));
    }

    @PostMapping("/policies/{policyId}/backfill/runs/{runId}/retry")
    @Operation(operationId = "orgNamespaceEnrollmentRetryBackfill")
    public ApiResponse<NamespaceEnrollmentBackfillRunResponse> retryBackfill(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @PathVariable @Positive long runId,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", backfill.retry(organizationId, principal.userId(), policyId, runId));
    }

    @GetMapping("/policies/{policyId}/grants")
    @Operation(operationId = "orgNamespaceEnrollmentListGrants")
    public ApiResponse<NamespaceEnrollmentGrantPageResponse> listGrants(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @RequestParam(required = false) @Positive Long namespaceId,
        @RequestParam(required = false) @Size(max = 128) String userId,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.listGrants(organizationId, principal.userId(), policyId, namespaceId, userId, page, size));
    }

    @PostMapping("/policies/{policyId}/grants/{grantId}/revoke")
    @Operation(operationId = "orgNamespaceEnrollmentRevokeGrant")
    public ApiResponse<NamespaceEnrollmentGrantResponse> revokeGrant(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @PathVariable @Positive long grantId,
        @Valid @RequestBody NamespaceEnrollmentVersionRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.revoke(organizationId, principal.userId(), policyId, grantId, request.version()));
    }

    @GetMapping("/policies/{policyId}/work")
    @Operation(operationId = "orgNamespaceEnrollmentListWork")
    public ApiResponse<NamespaceEnrollmentWorkPageResponse> listWork(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.listWork(organizationId, principal.userId(), policyId, page, size));
    }

    @PostMapping("/policies/{policyId}/work/{workId}/retry")
    @Operation(operationId = "orgNamespaceEnrollmentRetryWork")
    public ApiResponse<NamespaceEnrollmentWorkResponse> retryWork(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @PathVariable @Positive long workId,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.retryWork(organizationId, principal.userId(), policyId, workId));
    }

    @GetMapping("/policies/{policyId}/audit")
    @Operation(operationId = "orgNamespaceEnrollmentListAudit")
    public ApiResponse<NamespaceEnrollmentAuditPageResponse> listAudit(
        @PathVariable @NotBlank @Size(max = 64) String organizationId,
        @PathVariable @Positive long policyId,
        @RequestParam(required = false) @Size(min = 1, max = 128) String userId,
        @RequestParam(required = false) @Positive Long namespaceId,
        @RequestParam(required = false) @Size(min = 1, max = 256) String sourceKey,
        @RequestParam(required = false) @Size(min = 1, max = 64) String action,
        @RequestParam(required = false) @Positive Long revision,
        @RequestParam(required = false) @Pattern(regexp = "^(SUCCESS|DENIED|FAILED)$") String result,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.listAudit(organizationId, principal.userId(), policyId,
                userId, namespaceId, sourceKey, action, revision, result, page, size));
    }
}
