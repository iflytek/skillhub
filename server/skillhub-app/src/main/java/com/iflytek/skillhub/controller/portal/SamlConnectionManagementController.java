package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.LoginConnectionResponse;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.dto.SamlLoginConnection;
import com.iflytek.skillhub.service.EnterpriseConnectionAppService;
import com.iflytek.skillhub.service.SamlConnectionManagementService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
@RequestMapping("/api/v1/organizations/{organizationId}/login-connections")
@PreAuthorize("isAuthenticated()")
public class SamlConnectionManagementController extends BaseApiController {
    private final SamlConnectionManagementService service;
    private final EnterpriseConnectionAppService connections;

    public SamlConnectionManagementController(SamlConnectionManagementService service,
            EnterpriseConnectionAppService connections, ApiResponseFactory responses) {
        super(responses);
        this.service = service;
        this.connections = connections;
    }

    @PostMapping("/saml")
    public ApiResponse<LoginConnectionResponse> createSamlConnection(
            @PathVariable String organizationId, @AuthenticationPrincipal PlatformPrincipal principal,
            @Valid @RequestBody SamlLoginConnection.Create input) {
        return ok("response.success.created", service.create(organizationId, principal.userId(), input));
    }

    @PostMapping("/{connectionId}/saml-revisions")
    public ApiResponse<LoginConnectionResponse> reviseSamlConnection(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @Valid @RequestBody SamlLoginConnection.Revision input) {
        return ok("response.success.created", service.revise(organizationId, connectionId, principal.userId(), input));
    }

    @PostMapping("/{connectionId}/saml-rotate")
    public ApiResponse<LoginConnectionResponse> rotateSamlConnection(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @Valid @RequestBody SamlLoginConnection.Rotate input) {
        return ok("response.success.created", service.rotate(organizationId, connectionId, principal.userId(), input));
    }

    @PostMapping("/{connectionId}/saml-rollback")
    public ApiResponse<LoginConnectionResponse> rollbackSamlConnection(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @Valid @RequestBody SamlLoginConnection.Rollback input) {
        return ok("response.success.created", service.rollback(organizationId, connectionId, principal.userId(), input));
    }

    @PostMapping("/{connectionId}/saml-revoke")
    public ApiResponse<LoginConnectionResponse> revokeSamlConnection(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @Valid @RequestBody SamlLoginConnection.Revoke input) {
        return ok("response.success.updated", service.revoke(organizationId, connectionId, principal.userId(), input));
    }

    @PostMapping("/{connectionId}/saml-preview")
    public ApiResponse<SamlLoginConnection.Preview> previewSamlMetadata(
            @PathVariable String organizationId, @PathVariable String connectionId,
            @AuthenticationPrincipal PlatformPrincipal principal, @Valid @RequestBody SamlLoginConnection.Metadata input) {
        return ok("response.success.read", service.preview(organizationId, connectionId, principal.userId(), input));
    }

    @GetMapping("/{connectionId}/saml-revisions")
    public ApiResponse<PageResponse<LoginConnectionResponse.LoginConnectionRevisionResponse>> listSamlRevisions(
            @PathVariable String organizationId, @PathVariable String connectionId, @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok("response.success.read", connections.samlRevisions(organizationId, connectionId, principal.userId(), page, size));
    }

    @GetMapping(value = "/{connectionId}/saml-metadata", produces = MediaType.APPLICATION_XML_VALUE)
    public ResponseEntity<String> exportSamlMetadata(@PathVariable String organizationId, @PathVariable String connectionId,
                                                     @AuthenticationPrincipal PlatformPrincipal principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=skillhub-sp-metadata.xml")
                .contentType(MediaType.APPLICATION_XML).body(service.metadata(organizationId, connectionId, principal.userId()));
    }
}
