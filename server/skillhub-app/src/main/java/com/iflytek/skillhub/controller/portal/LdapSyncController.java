package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.LdapSyncDtos.*;
import com.iflytek.skillhub.service.directory.LdapBatchRegistration;
import com.iflytek.skillhub.service.directory.LdapSyncRuns;
import com.iflytek.skillhub.service.directory.LdapSyncService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/organizations/{organizationId}/ldap-directory")
@PreAuthorize("isAuthenticated()")
public class LdapSyncController extends BaseApiController {
    private final LdapSyncService service;
    private final LdapSyncRuns runs;
    private final LdapBatchRegistration batch;

    public LdapSyncController(LdapSyncService service, LdapSyncRuns runs, LdapBatchRegistration batch,
                              ApiResponseFactory responses) {
        super(responses);
        this.service = service;
        this.runs = runs;
        this.batch = batch;
    }

    @GetMapping
    public ApiResponse<Index> indexLdapDirectory(
            @PathVariable String organizationId, @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read",
                service.index(organizationId, principal.userId()));
    }

    @PostMapping
    public ApiResponse<Source> createLdapDirectory(
            @PathVariable String organizationId, @Valid @RequestBody Config request,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.created",
                service.create(organizationId, principal.userId(), request));
    }

    @PostMapping("/{connectionId}/configure")
    public ApiResponse<Source> configureLdapDirectory(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @RequestParam long version, @Valid @RequestBody Config request,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated",
                service.configure(new Scope(organizationId, connectionId), principal.userId(), version, request));
    }

    @PostMapping("/{connectionId}/secret")
    public ApiResponse<Source> rotateLdapDirectory(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @RequestParam long version, @Valid @RequestBody Secret request,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated",
                service.rotate(new Scope(organizationId, connectionId), principal.userId(), version, request));
    }

    @PostMapping("/{connectionId}/check")
    public ApiResponse<Source> checkLdapDirectory(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @RequestParam long version, @Valid @RequestBody Check request,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated",
                service.check(new Scope(organizationId, connectionId), principal.userId(), version, request));
    }

    @PostMapping("/{connectionId}/activate")
    public ApiResponse<Source> activateLdapDirectory(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @RequestParam long version, @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated",
                service.activate(new Scope(organizationId, connectionId), principal.userId(), version));
    }

    @PostMapping("/{connectionId}/suspend")
    public ApiResponse<Source> suspendLdapDirectory(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @RequestParam long version, @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated",
                service.suspend(new Scope(organizationId, connectionId), principal.userId(), version));
    }

    @PostMapping("/{connectionId}/schedule")
    public ApiResponse<Source> scheduleLdapDirectory(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @RequestParam long version, @Valid @RequestBody Schedule request,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated",
                service.schedule(new Scope(organizationId, connectionId), principal.userId(), version, request));
    }

    @PostMapping("/{connectionId}/approve-scope")
    public ApiResponse<Source> approveScopeLdapDirectory(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @RequestParam long version, @Valid @RequestBody Approval request,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated",
                service.approveScope(new Scope(organizationId, connectionId), principal.userId(), version, request));
    }

    @GetMapping("/{connectionId}/runs")
    public ApiResponse<List<Run>> historyLdapDirectory(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read",
                runs.history(new Scope(organizationId, connectionId), principal.userId()));
    }

    @PostMapping("/{connectionId}/preview")
    public ApiResponse<Run> previewLdapDirectory(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated",
                runs.preview(new Scope(organizationId, connectionId), principal.userId()));
    }

    @PostMapping("/{connectionId}/runs/{runId}/apply")
    public ApiResponse<Run> applyLdapDirectory(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @PathVariable String runId, @Valid @RequestBody Selection request,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated",
                runs.apply(new Scope(organizationId, connectionId), principal.userId(), runId, request));
    }

    @GetMapping("/{connectionId}/employees")
    public ApiResponse<List<Employee>> employeesLdapDirectory(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read",
                service.employees(new Scope(organizationId, connectionId), principal.userId()));
    }

    @PostMapping("/{connectionId}/unlink")
    public ApiResponse<List<Employee>> unlinkLdapDirectory(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @RequestParam long version, @Valid @RequestBody Unlink request,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated",
                service.unlink(new Scope(organizationId, connectionId), principal.userId(), version, request));
    }

    @GetMapping("/{connectionId}/candidates")
    public ApiResponse<List<Candidate>> candidatesLdapDirectory(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read",
                service.candidates(new Scope(organizationId, connectionId), principal.userId()));
    }

    @PostMapping("/{connectionId}/batch")
    public ApiResponse<Batch> checkBatchLdapDirectory(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @Valid @RequestBody Members request,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated",
                batch.check(service.context(organizationId, connectionId, principal.userId()),
                request.membershipIds(), principal.userId()));
    }

    @PostMapping("/{connectionId}/batch/{batchId}/confirm")
    public ApiResponse<Batch> confirmBatchLdapDirectory(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @PathVariable String batchId, @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.updated",
                batch.confirm(service.context(organizationId, connectionId, principal.userId()),
                batchId, principal.userId()));
    }
}
