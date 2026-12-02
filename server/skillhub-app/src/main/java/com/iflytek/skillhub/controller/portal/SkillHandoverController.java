package com.iflytek.skillhub.controller.portal;

import com.iflytek.skillhub.auth.rbac.PlatformPrincipal;
import com.iflytek.skillhub.controller.BaseApiController;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRecipient;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRequest;
import com.iflytek.skillhub.repository.HandoverRequestQueryRepository;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverService;
import com.iflytek.skillhub.dto.ApiResponse;
import com.iflytek.skillhub.dto.ApiResponseFactory;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.dto.handover.HandoverRequestItemResponse;
import com.iflytek.skillhub.dto.handover.SkillHandoverCapabilities;
import com.iflytek.skillhub.dto.handover.SkillHandoverRejectRequest;
import com.iflytek.skillhub.dto.handover.SkillHandoverResponse;
import com.iflytek.skillhub.dto.handover.SkillHandoverStartRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * Browser-session API for Skill handover (REQ-HO-01 to REQ-HO-04, REQ-HO-09).
 *
 * <p>Tokens never reach the domain service: the feature is a human maintenance action, not an
 * automation capability. The whole surface is hidden while the feature switch is off.
 */
@RestController
@RequestMapping({"/api/web", "/api/v1"})
public class SkillHandoverController extends BaseApiController {

    private final SkillHandoverService handoverService;
    private final HandoverRequestQueryRepository queryRepository;
    private final boolean enabled;

    public SkillHandoverController(SkillHandoverService handoverService,
                                   HandoverRequestQueryRepository queryRepository,
                                   ApiResponseFactory responseFactory,
                                   @Value("${skillhub.handover.enabled:false}") boolean enabled) {
        super(responseFactory);
        this.handoverService = handoverService;
        this.queryRepository = queryRepository;
        this.enabled = enabled;
    }

    @PostMapping("/skills/{skillId}/handover-requests")
    public ApiResponse<SkillHandoverResponse> start(@PathVariable Long skillId,
                                                    @Valid @RequestBody SkillHandoverStartRequest request,
                                                    @AuthenticationPrincipal PlatformPrincipal principal) {
        assertAvailable(principal);
        SkillHandoverRequest started = handoverService.start(skillId, request.kind(),
                request.toUserId(), principal.userId(), request.reason());
        return ok("response.success.created", SkillHandoverResponse.from(started));
    }

    /** Requests awaiting this user's decision (REQ-HO-02). */
    @GetMapping("/handover-requests/received")
    public ApiResponse<PageResponse<HandoverRequestItemResponse>> received(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        assertAvailable(principal);
        PageRequest pageable = PageRequest.of(Math.max(page, 0), clampSize(size));
        return ok("response.success.read", PageResponse.from(queryRepository.toItems(
                handoverService.listReceived(principal.userId(), pageable), principal.userId())));
    }

    /** Requests this user started (REQ-HO-02). */
    @GetMapping("/handover-requests/sent")
    public ApiResponse<PageResponse<HandoverRequestItemResponse>> sent(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        assertAvailable(principal);
        PageRequest pageable = PageRequest.of(Math.max(page, 0), clampSize(size));
        return ok("response.success.read", PageResponse.from(queryRepository.toItems(
                handoverService.listInitiated(principal.userId(), pageable), principal.userId())));
    }

    /** Which handover kinds the viewer may start for one Skill (REQ-HO-01, REQ-HO-09). */
    @GetMapping("/skills/{skillId}/handover-capabilities")
    public ApiResponse<SkillHandoverCapabilities> capabilities(@PathVariable Long skillId,
                                                               @AuthenticationPrincipal PlatformPrincipal principal) {
        assertAvailable(principal);
        return ok("response.success.read", new SkillHandoverCapabilities(
                handoverService.eligibleKinds(skillId, principal.userId()),
                handoverService.pendingForSkill(skillId).map(SkillHandoverRequest::getId).orElse(null)));
    }

    /** The pending request for one Skill, when the viewer takes part in it (REQ-HO-02). */
    @GetMapping("/skills/{skillId}/handover-request")
    public ApiResponse<HandoverRequestItemResponse> current(@PathVariable Long skillId,
                                                            @AuthenticationPrincipal PlatformPrincipal principal) {
        assertAvailable(principal);
        HandoverRequestItemResponse item = handoverService.pendingForSkill(skillId)
                .map(request -> queryRepository.toItem(request, principal.userId()))
                .orElse(null);
        return ok("response.success.read", item);
    }

    /** Eligible recipients for one Skill, paged and keyword-filtered (REQ-HO-02). */
    @GetMapping("/skills/{skillId}/handover-recipients")
    public ApiResponse<PageResponse<SkillHandoverResponse.Recipient>> recipients(
            @PathVariable Long skillId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        assertAvailable(principal);
        Page<SkillHandoverRecipient> recipients = handoverService.searchRecipients(
                skillId, principal.userId(), q, PageRequest.of(Math.max(page, 0), clampSize(size)));
        return ok("response.success.read",
                PageResponse.from(recipients.map(SkillHandoverResponse.Recipient::from)));
    }

    @PostMapping("/handover-requests/{id}/accept")
    public ApiResponse<SkillHandoverResponse> accept(@PathVariable Long id,
                                                     @AuthenticationPrincipal PlatformPrincipal principal) {
        assertAvailable(principal);
        return ok("response.success.updated",
                SkillHandoverResponse.from(handoverService.accept(id, principal.userId())));
    }

    @PostMapping("/handover-requests/{id}/reject")
    public ApiResponse<SkillHandoverResponse> reject(@PathVariable Long id,
                                                     @RequestBody(required = false) SkillHandoverRejectRequest request,
                                                     @AuthenticationPrincipal PlatformPrincipal principal) {
        assertAvailable(principal);
        String note = request == null ? null : request.note();
        return ok("response.success.updated",
                SkillHandoverResponse.from(handoverService.reject(id, principal.userId(), note)));
    }

    @PostMapping("/handover-requests/{id}/cancel")
    public ApiResponse<SkillHandoverResponse> cancel(@PathVariable Long id,
                                                     @AuthenticationPrincipal PlatformPrincipal principal) {
        assertAvailable(principal);
        return ok("response.success.updated",
                SkillHandoverResponse.from(handoverService.cancel(id, principal.userId())));
    }

    private static int clampSize(int size) {
        return Math.min(Math.max(size, 1), 100);
    }

    private void assertAvailable(PlatformPrincipal principal) {
        if (!enabled) {
            throw new DomainNotFoundException("error.skill.handover.disabled");
        }
        if (principal == null) {
            throw new DomainForbiddenException("error.auth.required");
        }
        if (principal.tokenCapabilities() != null) {
            throw new DomainForbiddenException("error.skill.handover.tokenNotAllowed");
        }
    }
}
