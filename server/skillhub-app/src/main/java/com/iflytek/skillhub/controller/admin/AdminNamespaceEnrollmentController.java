package com.iflytek.skillhub.controller.admin;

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
import java.util.List;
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
@RequestMapping("/api/v1/admin/namespace-enrollment")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class AdminNamespaceEnrollmentController extends BaseApiController {
    private final NamespaceEnrollmentPolicyService policies;
    private final NamespaceEnrollmentBackfillService backfill;

    public AdminNamespaceEnrollmentController(NamespaceEnrollmentPolicyService policies, NamespaceEnrollmentBackfillService backfill,
            ApiResponseFactory responses) {
        super(responses);
        this.policies = policies;
        this.backfill = backfill;
    }

    @GetMapping("/policies")
    @Operation(operationId = "adminNamespaceEnrollmentListPolicies")
    public ApiResponse<NamespaceEnrollmentPolicyListResponse> listPolicies(
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.list(null, principal.userId()));
    }

    @PostMapping("/policies")
    @Operation(operationId = "adminNamespaceEnrollmentCreatePolicy")
    public ApiResponse<NamespaceEnrollmentPolicyResponse> createPolicy(
        @Valid @RequestBody NamespaceEnrollmentCreatePolicyRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.create(null, principal.userId(), request));
    }

    @GetMapping("/targets")
    @Operation(operationId = "adminNamespaceEnrollmentSearchTargets")
    public ApiResponse<NamespaceEnrollmentTargetPageResponse> searchTargets(
        @RequestParam(required = false) @Size(max = 128) String q,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.searchTargets(null, principal.userId(), q, page, size));
    }

    @GetMapping("/targets/{namespaceSlug}/member-access")
    @Operation(operationId = "adminNamespaceEnrollmentGetMemberAccess")
    public ApiResponse<NamespaceEnrollmentMemberAccessResponse> getMemberAccess(
        @PathVariable String namespaceSlug,
        @RequestParam @NotBlank @Size(max = 128) String userId,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.memberAccess(null, principal.userId(), namespaceSlug, userId));
    }

    @GetMapping("/policies/{policyId}")
    @Operation(operationId = "adminNamespaceEnrollmentGetPolicy")
    public ApiResponse<NamespaceEnrollmentPolicyResponse> getPolicy(
        @PathVariable @Positive long policyId,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.get(null, principal.userId(), policyId));
    }

    @PostMapping("/policies/{policyId}/enable")
    @Operation(operationId = "adminNamespaceEnrollmentEnablePolicy")
    public ApiResponse<NamespaceEnrollmentPolicyResponse> enablePolicy(
        @PathVariable @Positive long policyId,
        @Valid @RequestBody NamespaceEnrollmentVersionRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.enable(null, principal.userId(), policyId, request.version()));
    }

    @PostMapping("/policies/{policyId}/pause")
    @Operation(operationId = "adminNamespaceEnrollmentPausePolicy")
    public ApiResponse<NamespaceEnrollmentPolicyResponse> pausePolicy(
        @PathVariable @Positive long policyId,
        @Valid @RequestBody NamespaceEnrollmentVersionRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.pause(null, principal.userId(), policyId, request.version()));
    }

    @PostMapping("/policies/{policyId}/impact-preview")
    @Operation(operationId = "adminNamespaceEnrollmentPreviewImpact")
    public ApiResponse<NamespaceEnrollmentImpactResponse> previewImpact(
        @PathVariable @Positive long policyId,
        @Valid @RequestBody NamespaceEnrollmentImpactRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.previewImpact(null, principal.userId(), policyId, request));
    }

    @PostMapping("/policies/{policyId}/impact-confirm")
    @Operation(operationId = "adminNamespaceEnrollmentApplyImpact")
    public ApiResponse<NamespaceEnrollmentPolicyResponse> applyImpact(
        @PathVariable @Positive long policyId,
        @Valid @RequestBody NamespaceEnrollmentImpactConfirmRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.applyImpact(null, principal.userId(), policyId, request));
    }

    @PostMapping("/policies/{policyId}/backfill/previews")
    @Operation(operationId = "adminNamespaceEnrollmentCreateBackfillPreview")
    public ApiResponse<NamespaceEnrollmentBackfillPreviewResponse> createBackfillPreview(
        @PathVariable @Positive long policyId,
        @Valid @RequestBody NamespaceEnrollmentBackfillPreviewRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", backfill.createPreview(null, principal.userId(), policyId, request));
    }

    @GetMapping("/policies/{policyId}/backfill/previews/{previewId}")
    @Operation(operationId = "adminNamespaceEnrollmentGetBackfillPreview")
    public ApiResponse<NamespaceEnrollmentBackfillPreviewResponse> getBackfillPreview(
        @PathVariable @Positive long policyId,
        @PathVariable UUID previewId,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", backfill.getPreview(null, principal.userId(), policyId, previewId, page, size));
    }

    @PostMapping("/policies/{policyId}/backfill/previews/{previewId}/confirm")
    @Operation(operationId = "adminNamespaceEnrollmentConfirmBackfill")
    public ApiResponse<NamespaceEnrollmentBackfillRunResponse> confirmBackfill(
        @PathVariable @Positive long policyId,
        @PathVariable UUID previewId,
        @Valid @RequestBody NamespaceEnrollmentBackfillConfirmRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", backfill.confirm(null, principal.userId(), policyId, previewId, request));
    }

    @GetMapping("/policies/{policyId}/backfill/runs")
    @Operation(operationId = "adminNamespaceEnrollmentListBackfillRuns")
    public ApiResponse<NamespaceEnrollmentRunPageResponse> listBackfillRuns(
        @PathVariable @Positive long policyId,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", backfill.listRuns(null, principal.userId(), policyId, page, size));
    }

    @GetMapping("/policies/{policyId}/backfill/runs/{runId}")
    @Operation(operationId = "adminNamespaceEnrollmentGetBackfillRun")
    public ApiResponse<NamespaceEnrollmentBackfillRunResponse> getBackfillRun(
        @PathVariable @Positive long policyId,
        @PathVariable @Positive long runId,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", backfill.getRun(null, principal.userId(), policyId, runId, page, size));
    }

    @PostMapping("/policies/{policyId}/backfill/runs/{runId}/retry")
    @Operation(operationId = "adminNamespaceEnrollmentRetryBackfill")
    public ApiResponse<NamespaceEnrollmentBackfillRunResponse> retryBackfill(
        @PathVariable @Positive long policyId,
        @PathVariable @Positive long runId,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", backfill.retry(null, principal.userId(), policyId, runId));
    }

    @GetMapping("/policies/{policyId}/grants")
    @Operation(operationId = "adminNamespaceEnrollmentListGrants")
    public ApiResponse<NamespaceEnrollmentGrantPageResponse> listGrants(
        @PathVariable @Positive long policyId,
        @RequestParam(required = false) @Positive Long namespaceId,
        @RequestParam(required = false) @Size(max = 128) String userId,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.listGrants(null, principal.userId(), policyId, namespaceId, userId, page, size));
    }

    @PostMapping("/policies/{policyId}/grants/{grantId}/revoke")
    @Operation(operationId = "adminNamespaceEnrollmentRevokeGrant")
    public ApiResponse<NamespaceEnrollmentGrantResponse> revokeGrant(
        @PathVariable @Positive long policyId,
        @PathVariable @Positive long grantId,
        @Valid @RequestBody NamespaceEnrollmentVersionRequest request,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.revoke(null, principal.userId(), policyId, grantId, request.version()));
    }

    @GetMapping("/policies/{policyId}/work")
    @Operation(operationId = "adminNamespaceEnrollmentListWork")
    public ApiResponse<NamespaceEnrollmentWorkPageResponse> listWork(
        @PathVariable @Positive long policyId,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.listWork(null, principal.userId(), policyId, page, size));
    }

    @PostMapping("/policies/{policyId}/work/{workId}/retry")
    @Operation(operationId = "adminNamespaceEnrollmentRetryWork")
    public ApiResponse<NamespaceEnrollmentWorkResponse> retryWork(
        @PathVariable @Positive long policyId,
        @PathVariable @Positive long workId,
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.retryWork(null, principal.userId(), policyId, workId));
    }

    @GetMapping("/policies/{policyId}/audit")
    @Operation(operationId = "adminNamespaceEnrollmentListAudit")
    public ApiResponse<NamespaceEnrollmentAuditPageResponse> listAudit(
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
        return ok("response.success", policies.listAudit(null, principal.userId(), policyId,
                userId, namespaceId, sourceKey, action, revision, result, page, size));
    }

    @GetMapping("/sources")
    @Operation(operationId = "adminNamespaceEnrollmentListSources")
    public ApiResponse<List<NamespaceEnrollmentSourceResponse>> listSources(
        @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success", policies.sources(principal.userId()));
    }
}
