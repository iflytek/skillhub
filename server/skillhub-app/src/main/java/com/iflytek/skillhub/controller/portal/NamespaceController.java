package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.BatchMemberRequest;
import com.iflytek.skillhub.dto.BatchMemberResponse;
import com.iflytek.skillhub.dto.MemberRequest;
import com.iflytek.skillhub.dto.MemberResponse;
import com.iflytek.skillhub.dto.MessageResponse;
import com.iflytek.skillhub.dto.MyNamespaceResponse;
import com.iflytek.skillhub.dto.NamespaceCandidateUserResponse;
import com.iflytek.skillhub.dto.NamespaceLifecycleRequest;
import com.iflytek.skillhub.dto.NamespaceRequest;
import com.iflytek.skillhub.dto.NamespaceResponse;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.dto.ownership.DepartedSkillResponse;
import com.iflytek.skillhub.dto.ownership.MemberRemovalImpactResponse;
import com.iflytek.skillhub.dto.ownership.SkillRemediationRequest;
import com.iflytek.skillhub.dto.ownership.SkillConversionProgressResponse;
import com.iflytek.skillhub.dto.TeamAutoPublicationRequest;
import com.iflytek.skillhub.dto.TransferOwnershipRequest;
import com.iflytek.skillhub.dto.UpdateMemberRoleRequest;
import com.iflytek.skillhub.exception.UnauthorizedException;
import com.iflytek.skillhub.service.AuditRequestContext;
import com.iflytek.skillhub.service.GovernanceWorkflowAppService;
import com.iflytek.skillhub.service.NamespacePortalCommandAppService;
import com.iflytek.skillhub.service.NamespacePortalQueryAppService;
import com.iflytek.skillhub.service.NamespaceMemberCandidateService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Namespace portal endpoints for discovery, membership management, and
 * namespace governance operations.
 */
@RestController
@RequestMapping({"/api/v1", "/api/web"})
public class NamespaceController extends BaseApiController {

    private final NamespacePortalQueryAppService namespacePortalQueryAppService;
    private final NamespacePortalCommandAppService namespacePortalCommandAppService;
    private final NamespaceMemberCandidateService namespaceMemberCandidateService;
    private final GovernanceWorkflowAppService governanceWorkflowAppService;

    public NamespaceController(NamespacePortalQueryAppService namespacePortalQueryAppService,
                               NamespacePortalCommandAppService namespacePortalCommandAppService,
                               NamespaceMemberCandidateService namespaceMemberCandidateService,
                               GovernanceWorkflowAppService governanceWorkflowAppService,
                               ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.namespacePortalQueryAppService = namespacePortalQueryAppService;
        this.namespacePortalCommandAppService = namespacePortalCommandAppService;
        this.namespaceMemberCandidateService = namespaceMemberCandidateService;
        this.governanceWorkflowAppService = governanceWorkflowAppService;
    }

    @GetMapping("/namespaces")
    public ApiResponse<PageResponse<NamespaceResponse>> listNamespaces(
            Pageable pageable,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read",
                namespacePortalQueryAppService.listNamespaces(pageable, userNsRoles, platformRoles(principal)));
    }

    @GetMapping("/me/namespaces")
    public ApiResponse<List<MyNamespaceResponse>> listMyNamespaces(
            @RequestAttribute("userId") String userId,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read",
                namespacePortalQueryAppService.listMyNamespaces(userNsRoles, platformRoles(principal)));
    }

    @GetMapping("/me/namespaces/page")
    public ApiResponse<PageResponse<MyNamespaceResponse>> listMyNamespacesPage(
            Pageable pageable,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read",
                namespacePortalQueryAppService.listMyNamespacesPage(pageable, userNsRoles, platformRoles(principal)));
    }

    @GetMapping("/namespaces/{slug}")
    public ApiResponse<NamespaceResponse> getNamespace(@PathVariable String slug,
                                                       @RequestAttribute("userId") String userId,
                                                       @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> userNsRoles,
                                                       @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read",
                namespacePortalQueryAppService.getNamespace(slug, userId, userNsRoles, platformRoles(principal)));
    }

    @PostMapping("/namespaces")
    public ApiResponse<NamespaceResponse> createNamespace(
            @Valid @RequestBody NamespaceRequest request,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.created",
                namespacePortalCommandAppService.createNamespace(request, principal));
    }

    @PutMapping("/namespaces/{slug}")
    public ApiResponse<NamespaceResponse> updateNamespace(
            @PathVariable String slug,
            @RequestBody NamespaceRequest request,
            @RequestAttribute("userId") String userId) {
        return ok("response.success.updated",
                namespacePortalCommandAppService.updateNamespace(slug, request, userId));
    }

    @DeleteMapping("/namespaces/{slug}")
    public ApiResponse<MessageResponse> deleteNamespace(
            @PathVariable String slug,
            @RequestAttribute("userId") String userId) {
        return ok("response.success.deleted",
                namespacePortalCommandAppService.deleteNamespace(slug, userId));
    }

    @PostMapping("/namespaces/{slug}/freeze")
    public ApiResponse<NamespaceResponse> freezeNamespace(@PathVariable String slug,
                                                          @RequestBody(required = false) NamespaceLifecycleRequest request,
                                                          @RequestAttribute("userId") String userId,
                                                          HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                governanceWorkflowAppService.freezeNamespace(
                        slug,
                        request,
                        userId,
                        AuditRequestContext.from(httpRequest)));
    }

    @PostMapping("/namespaces/{slug}/unfreeze")
    public ApiResponse<NamespaceResponse> unfreezeNamespace(@PathVariable String slug,
                                                            @RequestAttribute("userId") String userId,
                                                            HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                governanceWorkflowAppService.unfreezeNamespace(
                        slug,
                        userId,
                        AuditRequestContext.from(httpRequest)));
    }

    @PostMapping("/namespaces/{slug}/archive")
    public ApiResponse<NamespaceResponse> archiveNamespace(@PathVariable String slug,
                                                           @RequestBody(required = false) NamespaceLifecycleRequest request,
                                                           @RequestAttribute("userId") String userId,
                                                           HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                governanceWorkflowAppService.archiveNamespace(
                        slug,
                        request,
                        userId,
                        AuditRequestContext.from(httpRequest)));
    }

    @PostMapping("/namespaces/{slug}/restore")
    public ApiResponse<NamespaceResponse> restoreNamespace(@PathVariable String slug,
                                                           @RequestAttribute("userId") String userId,
                                                           HttpServletRequest httpRequest) {
        return ok("response.success.updated",
                governanceWorkflowAppService.restoreNamespace(
                        slug,
                        userId,
                        AuditRequestContext.from(httpRequest)));
    }

    @GetMapping("/namespaces/{slug}/members")
    public ApiResponse<PageResponse<MemberResponse>> listMembers(@PathVariable String slug,
                                                                 Pageable pageable,
                                                                 @RequestAttribute("userId") String userId,
                                                                 @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read",
                namespacePortalQueryAppService.listMembers(slug, pageable, userId,
                        principal != null && "api_token".equals(principal.oauthProvider()) ? Set.of() : platformRoles(principal)));
    }

    /** Explicitly convert one historical Skill whose owner left the namespace (REQ-DEP-05). */
    @PostMapping("/namespaces/{slug}/ownership/departed/{skillId}/convert")
    public ApiResponse<MessageResponse> convertDepartedSkill(
            @PathVariable String slug,
            @PathVariable Long skillId,
            @RequestBody(required = false) SkillRemediationRequest request,
            @RequestAttribute("userId") String userId) {
        String reason = request == null ? null : request.reason();
        return ok("response.success.updated",
                namespacePortalCommandAppService.remediateDepartedSkill(slug, skillId, reason, userId));
    }

    /** What removing one member would take away, shown before the operator confirms (REQ-DEP-06). */
    @GetMapping("/namespaces/{slug}/members/{userId}/removal-impact")
    public ApiResponse<MemberRemovalImpactResponse> memberRemovalImpact(
            @PathVariable String slug,
            @PathVariable("userId") String memberUserId,
            @RequestAttribute("userId") String userId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read", namespacePortalQueryAppService.memberRemovalImpact(
                slug, memberUserId, userId, platformRoles(principal)));
    }

    /** Historical Skills whose owner left the namespace (REQ-DEP-05). Nothing is converted here. */
    @GetMapping("/namespaces/{slug}/ownership/departed")
    public ApiResponse<PageResponse<DepartedSkillResponse>> listDepartedOwnedSkills(
            @PathVariable String slug,
            @RequestParam(required = false) String keyword,
            Pageable pageable,
            @RequestAttribute("userId") String userId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read", namespacePortalQueryAppService.listDepartedOwnedSkills(
                slug, keyword, pageable, userId, platformRoles(principal)));
    }

    /** Namespace-owned Skills nobody maintains (REQ-DEP-06). */
    @GetMapping("/namespaces/{slug}/ownership/without-maintainer")
    public ApiResponse<PageResponse<DepartedSkillResponse>> listSkillsWithoutMaintainer(
            @PathVariable String slug,
            @RequestParam(required = false) String keyword,
            Pageable pageable,
            @RequestAttribute("userId") String userId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read", namespacePortalQueryAppService.listSkillsWithoutMaintainer(
                slug, keyword, pageable, userId, platformRoles(principal)));
    }

    /** Unfinished removal conversions with their item progress (REQ-DEP-09). */
    @GetMapping("/namespaces/{slug}/ownership/conversions")
    public ApiResponse<List<SkillConversionProgressResponse>> listConversionProgress(
            @PathVariable String slug,
            @RequestParam(defaultValue = "20") int limit,
            @RequestAttribute("userId") String userId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read", namespacePortalQueryAppService.listConversionProgress(
                slug, Math.min(Math.max(limit, 1), 100), userId, platformRoles(principal)));
    }

    private void requireBrowserSession(PlatformPrincipal principal, HttpServletRequest request) {
        if (principal == null || "api_token".equals(principal.oauthProvider()) || request.getSession(false) == null) {
            throw new UnauthorizedException("error.auth.required");
        }
    }

    private Set<String> platformRoles(PlatformPrincipal principal) {
        return principal != null && principal.platformRoles() != null
                ? principal.platformRoles()
                : Set.of();
    }

    @com.iflytek.skillhub.ratelimit.RateLimit(category = "namespace-member-search", authenticated = 60, anonymous = 0)
    @GetMapping("/namespaces/{slug}/member-candidates")
    public ApiResponse<List<NamespaceCandidateUserResponse>> searchMemberCandidates(
            @PathVariable String slug,
            @RequestParam String search,
            @RequestParam(defaultValue = "10") int size,
            @RequestAttribute("userId") String userId) {
        return ok("response.success.read", namespaceMemberCandidateService.searchCandidates(slug, search, userId, size));
    }

    @PostMapping("/namespaces/{slug}/members")
    public ApiResponse<MemberResponse> addMember(
            @PathVariable String slug,
            @Valid @RequestBody MemberRequest request,
            @RequestAttribute("userId") String userId) {
        return ok("response.success.created",
                namespacePortalCommandAppService.addMember(slug, request.userId(), request.role(), userId));
    }

    @PostMapping("/namespaces/{slug}/members/batch")
    public ApiResponse<BatchMemberResponse> batchAddMembers(
            @PathVariable String slug,
            @Valid @RequestBody BatchMemberRequest request,
            @RequestAttribute("userId") String userId) {
        return ok("response.success.created",
                namespacePortalCommandAppService.batchAddMembers(slug, request.members(), userId));
    }

    @DeleteMapping("/namespaces/{slug}/members/{userId}")
    public ApiResponse<MessageResponse> removeMember(
            @PathVariable String slug,
            @PathVariable("userId") String memberUserId,
            @RequestAttribute("userId") String operatorUserId) {
        return ok("response.success.deleted",
                namespacePortalCommandAppService.removeMember(slug, memberUserId, operatorUserId));
    }

    @PutMapping("/namespaces/{slug}/members/{userId}/role")
    public ApiResponse<MemberResponse> updateMemberRole(
            @PathVariable String slug,
            @PathVariable String userId,
            @Valid @RequestBody UpdateMemberRoleRequest request,
            @RequestAttribute("userId") String operatorUserId) {
        return ok("response.success.updated",
                namespacePortalCommandAppService.updateMemberRole(slug, userId, request, operatorUserId));
    }

    /**
     * Session-only management of team-only automatic publication. API tokens are rejected by the
     * route policy and again here, so no token scope can grant or revoke this permission.
     */
    @PutMapping("/namespaces/{slug}/members/{userId}/team-auto-publication")
    public ApiResponse<MemberResponse> updateTeamAutoPublication(
            @PathVariable String slug,
            @PathVariable String userId,
            @Valid @RequestBody TeamAutoPublicationRequest request,
            @RequestAttribute("userId") String operatorUserId,
            @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest httpRequest) {
        requireBrowserSession(principal, httpRequest);
        return ok("response.success.updated",
                namespacePortalCommandAppService.setTeamAutoPublication(
                        slug,
                        userId,
                        request.granted(),
                        operatorUserId));
    }

    @PostMapping("/namespaces/{slug}/transfer-ownership")
    public ApiResponse<MessageResponse> transferOwnership(
            @PathVariable String slug,
            @Valid @RequestBody TransferOwnershipRequest request,
            @RequestAttribute("userId") String currentOwnerId) {
        return ok("response.success.updated",
                namespacePortalCommandAppService.transferOwnership(slug, request.newOwnerId(), currentOwnerId));
    }
}
