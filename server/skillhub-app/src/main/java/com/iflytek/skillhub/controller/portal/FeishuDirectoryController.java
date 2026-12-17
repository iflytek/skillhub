package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.DirectoryRemovalReview;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.DirectoryScheduleRequest;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.FeishuDirectoryIndex;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.FeishuDirectoryRun;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.FeishuDirectorySource;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.FeishuDirectorySourceRequest;
import com.iflytek.skillhub.service.directory.FeishuDirectoryReconciliationService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations/{organizationId}/directory-reconciliation")
@PreAuthorize("isAuthenticated()")
public class FeishuDirectoryController extends BaseApiController {

    private final FeishuDirectoryReconciliationService service;

    public FeishuDirectoryController(FeishuDirectoryReconciliationService service, ApiResponseFactory responses) {
        super(responses);
        this.service = service;
    }

    @GetMapping
    public ApiResponse<FeishuDirectoryIndex> listFeishuSources(
            @PathVariable String organizationId, @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read", service.index(organizationId, principal.userId()));
    }

    @PostMapping
    public ApiResponse<FeishuDirectorySource> createFeishuSource(
            @PathVariable String organizationId, @Valid @RequestBody FeishuDirectorySourceRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created", service.create(organizationId, principal.userId(), request.groupId()));
    }

    @PostMapping("/profiles/{key}")
    public ApiResponse<FeishuDirectorySource> createDirectoryPullSource(
            @PathVariable String organizationId, @PathVariable String key,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created", service.createProfile(organizationId, principal.userId(), key));
    }

    @PostMapping("/{connectionId}/schedule")
    public ApiResponse<FeishuDirectorySource> scheduleDirectoryPreview(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @Valid @RequestBody DirectoryScheduleRequest request, @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated", service.schedule(new Scope(organizationId, connectionId),
                principal.userId(), request.minutes()));
    }

    @PostMapping("/{connectionId}/test")
    public ApiResponse<FeishuDirectorySource> testFeishuSource(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read", service.test(new Scope(organizationId, connectionId), principal.userId()));
    }

    @PostMapping("/{connectionId}/activate")
    public ApiResponse<FeishuDirectorySource> activateFeishuSource(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated",
                service.activate(new Scope(organizationId, connectionId), principal.userId()));
    }

    @PostMapping("/{connectionId}/suspend")
    public ApiResponse<FeishuDirectorySource> suspendFeishuSource(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated", service.suspend(new Scope(organizationId, connectionId), principal.userId()));
    }

    @PostMapping("/{connectionId}/preview")
    public ApiResponse<FeishuDirectoryRun> previewFeishuReconciliation(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.created", service.preview(new Scope(organizationId, connectionId), principal.userId()));
    }

    @GetMapping("/{connectionId}/runs")
    public ApiResponse<List<FeishuDirectoryRun>> listFeishuReconciliations(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.read", service.history(new Scope(organizationId, connectionId), principal.userId()));
    }

    @PostMapping("/{connectionId}/runs/{runId}/apply")
    public ApiResponse<FeishuDirectoryRun> applyFeishuReconciliation(
            @PathVariable String organizationId, @PathVariable String connectionId, @PathVariable String runId,
            @RequestBody(required = false) DirectoryRemovalReview review,
            @AuthenticationPrincipal PlatformPrincipal principal
    ) {
        return ok("response.success.updated",
                service.apply(new Scope(organizationId, connectionId), principal.userId(), runId, review));
    }
}
