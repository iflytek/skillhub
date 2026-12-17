package com.iflytek.skillhub.controller.admin;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.GithubSyncTrustGrantRequest;
import com.iflytek.skillhub.dto.GithubSyncTrustResponse;
import com.iflytek.skillhub.service.AuditRequestContext;
import com.iflytek.skillhub.service.GithubSyncTrustAppService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/github-sync/sources/{sourceId}/trust")
@PreAuthorize("hasRole('SUPER_ADMIN')")
@Tag(name = "GitHub Sync Admin")
public class AdminGithubSyncTrustController extends BaseApiController {
    private final GithubSyncTrustAppService trust;

    public AdminGithubSyncTrustController(ApiResponseFactory factory, GithubSyncTrustAppService trust) {
        super(factory);
        this.trust = trust;
    }

    @GetMapping
    @Operation(summary = "读取平台 GitHub 来源的自动发布信任状态")
    public ResponseEntity<ApiResponse<GithubSyncTrustResponse>> getSourceTrust(@PathVariable long sourceId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ok("response.success.read", trust.get(sourceId)));
    }

    @PutMapping
    @Operation(summary = "授信或撤销平台 GitHub 来源的自动发布信任")
    public ResponseEntity<ApiResponse<GithubSyncTrustResponse>> updateSourceTrust(
            @PathVariable long sourceId,
            @Valid @RequestBody GithubSyncTrustGrantRequest body,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ok("response.success.updated", trust.update(sourceId, Boolean.TRUE.equals(body.granted()),
                        body.reason(), principal.userId(), AuditRequestContext.from(request))));
    }
}
