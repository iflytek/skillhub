package com.iflytek.skillhub.service;

import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.skill.service.SkillDownloadService;
import com.iflytek.skillhub.dto.AdminSkillActionRequest;
import com.iflytek.skillhub.dto.NamespaceLifecycleRequest;
import com.iflytek.skillhub.dto.NamespaceResponse;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.dto.PromotionResponseDto;
import com.iflytek.skillhub.dto.ReviewSkillDetailResponse;
import com.iflytek.skillhub.dto.ReviewProgressPageResponse;
import com.iflytek.skillhub.dto.ReviewTaskResponse;
import com.iflytek.skillhub.dto.SkillLifecycleMutationResponse;
import com.iflytek.skillhub.dto.SkillVersionRereleaseRequest;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Workflow-facing application facade for moderation and lifecycle actions.
 *
 * <p>This service provides one explicit application-layer owner for namespace
 * governance, skill lifecycle mutations, review workflow operations, and
 * promotion workflow operations while delegating the detailed behavior to the
 * existing app services.
 */
@Service
public class GovernanceWorkflowAppService {

    private final ReviewPortalAppService reviewPortalAppService;
    private final ReviewSkillDetailAppService reviewSkillDetailAppService;
    private final PromotionPortalAppService promotionPortalAppService;
    private final SkillLifecycleAppService skillLifecycleAppService;
    private final NamespacePortalCommandAppService namespacePortalCommandAppService;

    public GovernanceWorkflowAppService(ReviewPortalAppService reviewPortalAppService,
                                        ReviewSkillDetailAppService reviewSkillDetailAppService,
                                        PromotionPortalAppService promotionPortalAppService,
                                        SkillLifecycleAppService skillLifecycleAppService,
                                        NamespacePortalCommandAppService namespacePortalCommandAppService) {
        this.reviewPortalAppService = reviewPortalAppService;
        this.reviewSkillDetailAppService = reviewSkillDetailAppService;
        this.promotionPortalAppService = promotionPortalAppService;
        this.skillLifecycleAppService = skillLifecycleAppService;
        this.namespacePortalCommandAppService = namespacePortalCommandAppService;
    }

    public ReviewTaskResponse submitReview(Long skillVersionId,
                                           String userId,
                                           Map<Long, NamespaceRole> userNsRoles,
                                           AuditRequestContext auditContext) {
        return reviewPortalAppService.submitReview(skillVersionId, userId, userNsRoles, auditContext);
    }

    public ReviewTaskResponse approveReview(Long reviewTaskId,
                                            String comment,
                                            String userId,
                                            Map<Long, NamespaceRole> userNsRoles,
                                            AuditRequestContext auditContext) {
        return reviewPortalAppService.approveReview(reviewTaskId, comment, userId, userNsRoles, auditContext);
    }

    public ReviewTaskResponse rejectReview(Long reviewTaskId,
                                           String comment,
                                           String userId,
                                           Map<Long, NamespaceRole> userNsRoles,
                                           AuditRequestContext auditContext) {
        return reviewPortalAppService.rejectReview(reviewTaskId, comment, userId, userNsRoles, auditContext);
    }

    public void withdrawReviewTask(Long reviewTaskId,
                                   String userId,
                                   Map<Long, NamespaceRole> userNsRoles,
                                   AuditRequestContext auditContext) {
        reviewPortalAppService.withdrawReview(reviewTaskId, userId, userNsRoles, auditContext);
    }

    public PageResponse<ReviewTaskResponse> listReviews(String status,
                                                        Long namespaceId,
                                                        int page,
                                                        int size,
                                                        String sortDirection,
                                                        String userId,
                                                        Map<Long, NamespaceRole> userNsRoles) {
        return reviewPortalAppService.listReviews(status, namespaceId, page, size, sortDirection, userId, userNsRoles);
    }

    public List<com.iflytek.skillhub.dto.ReviewScopeResponse> listReviewScopes(
            String userId, Map<Long, NamespaceRole> userNsRoles) {
        return reviewPortalAppService.listReviewScopes(userId, userNsRoles);
    }

    public PageResponse<ReviewTaskResponse> listReviewQueue(String status, Long namespaceId,
            String query, String reviewKind, String originType, String scanVerdict, int page, int size,
            String sortDirection, String userId, Map<Long, NamespaceRole> userNsRoles) {
        return reviewPortalAppService.listReviewQueue(status, namespaceId, query, reviewKind,
                originType, scanVerdict, page, size, sortDirection, userId, userNsRoles);
    }

    public PageResponse<ReviewTaskResponse> listSyncReviews(String status,
                                                            Long namespaceId,
                                                            int page,
                                                            int size,
                                                            String sortDirection,
                                                            String userId,
                                                            Map<Long, NamespaceRole> userNsRoles) {
        return reviewPortalAppService.listSyncReviews(
                status, namespaceId, page, size, sortDirection, userId, userNsRoles);
    }

    public PageResponse<ReviewTaskResponse> listPendingReviews(Long namespaceId,
                                                               int page,
                                                               int size,
                                                               String userId,
                                                               Map<Long, NamespaceRole> userNsRoles) {
        return reviewPortalAppService.listPendingReviews(namespaceId, page, size, userId, userNsRoles);
    }

    public PageResponse<ReviewTaskResponse> listMyReviewSubmissions(int page, int size, String userId) {
        return reviewPortalAppService.listMySubmissions(page, size, userId);
    }

    public ReviewProgressPageResponse listMyReviewProgress(
            String subjectType,
            String status,
            String query,
            int page,
            int size,
            String userId) {
        return reviewPortalAppService.listMyProgress(subjectType, status, query, page, size, userId);
    }

    public List<ReviewTaskResponse> listMyReviewAttempts(Long reviewTaskId,
                                                         String userId,
                                                         Map<Long, NamespaceRole> userNsRoles) {
        return reviewPortalAppService.listMyAttempts(reviewTaskId, userId, userNsRoles);
    }

    public List<ReviewTaskResponse> listReviewAttempts(
            Long reviewTaskId,
            String userId,
            Map<Long, NamespaceRole> userNsRoles) {
        return reviewPortalAppService.listReviewAttempts(reviewTaskId, userId, userNsRoles);
    }

    public ReviewTaskResponse getReviewDetail(Long reviewTaskId,
                                              String userId,
                                              Map<Long, NamespaceRole> userNsRoles) {
        return reviewPortalAppService.getReviewDetail(reviewTaskId, userId, userNsRoles);
    }

    public ReviewSkillDetailResponse getReviewSkillDetail(Long reviewTaskId,
                                                          String userId,
                                                          Map<Long, NamespaceRole> userNsRoles) {
        return reviewSkillDetailAppService.getReviewSkillDetail(
                reviewTaskId,
                userId,
                userNsRoles != null ? userNsRoles : Map.of()
        );
    }

    public ReviewSkillDetailResponse getReviewSkillDetail(Long reviewTaskId,
                                                          String userId,
                                                          Map<Long, NamespaceRole> userNsRoles,
                                                          boolean includeDocumentation) {
        if (includeDocumentation) {
            return getReviewSkillDetail(reviewTaskId, userId, userNsRoles);
        }
        return reviewSkillDetailAppService.getReviewSkillDetail(
                reviewTaskId,
                userId,
                userNsRoles != null ? userNsRoles : Map.of(),
                includeDocumentation
        );
    }

    public SkillDownloadService.DownloadResult downloadReviewPackage(Long reviewTaskId,
                                                                     String userId,
                                                                     Map<Long, NamespaceRole> userNsRoles) {
        return reviewSkillDetailAppService.downloadReviewPackage(
                reviewTaskId,
                userId,
                userNsRoles != null ? userNsRoles : Map.of()
        );
    }

    /**
     * Reads a single file from the review-bound skill version.
     * Delegates to ReviewSkillDetailAppService for authorization and file access.
     */
    public InputStream getReviewFileContent(Long reviewTaskId,
                                            String filePath,
                                            String userId,
                                            Map<Long, NamespaceRole> userNsRoles) {
        return getReviewFileContent(reviewTaskId, filePath, userId, userNsRoles, false);
    }

    public InputStream getReviewFileContent(Long reviewTaskId,
                                            String filePath,
                                            String userId,
                                            Map<Long, NamespaceRole> userNsRoles,
                                            boolean preview) {
        return reviewSkillDetailAppService.getReviewFileContent(
                reviewTaskId,
                filePath,
                userId,
                userNsRoles != null ? userNsRoles : Map.of(),
                preview
        );
    }

    public PromotionResponseDto submitPromotion(Long sourceSkillId,
                                                Long sourceVersionId,
                                                Long targetNamespaceId,
                                                String userId,
                                                Map<Long, NamespaceRole> userNsRoles,
                                                AuditRequestContext auditContext) {
        return promotionPortalAppService.submitPromotion(
                sourceSkillId,
                sourceVersionId,
                targetNamespaceId,
                userId,
                userNsRoles,
                auditContext
        );
    }

    public PromotionResponseDto approvePromotion(Long promotionId,
                                                 String comment,
                                                 String userId,
                                                 AuditRequestContext auditContext) {
        return promotionPortalAppService.approvePromotion(promotionId, comment, userId, auditContext);
    }

    public PromotionResponseDto rejectPromotion(Long promotionId,
                                                String comment,
                                                String userId,
                                                AuditRequestContext auditContext) {
        return promotionPortalAppService.rejectPromotion(promotionId, comment, userId, auditContext);
    }

    public PageResponse<PromotionResponseDto> listPromotions(String status,
                                                             int page,
                                                             int size,
                                                             String sortBy,
                                                             String sortDirection,
                                                             String userId) {
        return promotionPortalAppService.listPromotions(status, page, size, sortBy, sortDirection, userId);
    }

    public PageResponse<PromotionResponseDto> listPendingPromotions(int page, int size, String userId) {
        return promotionPortalAppService.listPendingPromotions(page, size, userId);
    }

    public PromotionResponseDto getPromotionDetail(Long promotionId, String userId) {
        return promotionPortalAppService.getPromotionDetail(promotionId, userId);
    }

    public com.iflytek.skillhub.domain.review.PromotionState getPromotionSourceState(
            Long sourceSkillId, String userId, Map<Long, NamespaceRole> userNsRoles) {
        return promotionPortalAppService.getSourceState(sourceSkillId, userId, userNsRoles);
    }

    public SkillLifecycleMutationResponse archiveSkill(String namespace,
                                                       String slug,
                                                       AdminSkillActionRequest request,
                                                       String userId,
                                                       Map<Long, NamespaceRole> userNsRoles,
                                                       AuditRequestContext auditContext) {
        return skillLifecycleAppService.archiveSkill(namespace, slug, request, userId, userNsRoles, auditContext);
    }

    public SkillLifecycleMutationResponse unarchiveSkill(String namespace,
                                                         String slug,
                                                         String userId,
                                                         Map<Long, NamespaceRole> userNsRoles,
                                                         AuditRequestContext auditContext) {
        return skillLifecycleAppService.unarchiveSkill(namespace, slug, userId, userNsRoles, auditContext);
    }

    public SkillLifecycleMutationResponse deleteVersion(String namespace,
                                                        String slug,
                                                        String version,
                                                        String userId,
                                                        Map<Long, NamespaceRole> userNsRoles,
                                                        AuditRequestContext auditContext) {
        return skillLifecycleAppService.deleteVersion(namespace, slug, version, userId, userNsRoles, auditContext);
    }

    public SkillLifecycleMutationResponse yankVersion(String namespace,
                                                      String slug,
                                                      String version,
                                                      AdminSkillActionRequest request,
                                                      String userId,
                                                      Map<Long, NamespaceRole> userNsRoles,
                                                      AuditRequestContext auditContext) {
        return skillLifecycleAppService.yankVersion(
                namespace,
                slug,
                version,
                request,
                userId,
                userNsRoles,
                auditContext
        );
    }

    public SkillLifecycleMutationResponse withdrawReviewVersion(String namespace,
                                                                String slug,
                                                                String version,
                                                                String userId,
                                                                AuditRequestContext auditContext) {
        return skillLifecycleAppService.withdrawReview(namespace, slug, version, userId, auditContext);
    }

    public SkillLifecycleMutationResponse rereleaseVersion(String namespace,
                                                           String slug,
                                                           String version,
                                                           SkillVersionRereleaseRequest request,
                                                           String userId,
                                                           Map<Long, NamespaceRole> userNsRoles,
                                                           AuditRequestContext auditContext,
                                                           Set<String> tokenCapabilities) {
        return skillLifecycleAppService.rereleaseVersion(namespace, slug, version, request,
                userId, userNsRoles, auditContext, tokenCapabilities);
    }

    public NamespaceResponse freezeNamespace(String slug,
                                             NamespaceLifecycleRequest request,
                                             String userId,
                                             AuditRequestContext auditContext) {
        return namespacePortalCommandAppService.freezeNamespace(slug, request, userId, auditContext);
    }

    public NamespaceResponse unfreezeNamespace(String slug,
                                               String userId,
                                               AuditRequestContext auditContext) {
        return namespacePortalCommandAppService.unfreezeNamespace(slug, userId, auditContext);
    }

    public NamespaceResponse archiveNamespace(String slug,
                                              NamespaceLifecycleRequest request,
                                              String userId,
                                              AuditRequestContext auditContext) {
        return namespacePortalCommandAppService.archiveNamespace(slug, request, userId, auditContext);
    }

    public NamespaceResponse restoreNamespace(String slug,
                                              String userId,
                                              AuditRequestContext auditContext) {
        return namespacePortalCommandAppService.restoreNamespace(slug, userId, auditContext);
    }

    public SkillLifecycleMutationResponse submitForReview(String namespace,
                                                           String slug,
                                                           String version,
                                                           String targetVisibility,
                                                           String userId,
                                                           Map<Long, NamespaceRole> userNsRoles,
                                                           AuditRequestContext auditContext) {
        return skillLifecycleAppService.submitForReview(
                namespace,
                slug,
                version,
                targetVisibility,
                userId,
                userNsRoles,
                auditContext);
    }

    public SkillLifecycleMutationResponse confirmPublish(String namespace,
                                                          String slug,
                                                          String version,
                                                          String userId,
                                                          Map<Long, NamespaceRole> userNsRoles,
                                                          AuditRequestContext auditContext) {
        return confirmPublish(namespace, slug, version, userId, userNsRoles, auditContext, null);
    }

    public SkillLifecycleMutationResponse confirmPublish(String namespace, String slug, String version,
                                                         String userId, Map<Long, NamespaceRole> userNsRoles,
                                                         AuditRequestContext auditContext,
                                                         java.util.Set<String> tokenCapabilities) {
        if (tokenCapabilities != null) {
            return skillLifecycleAppService.confirmPublish(
                    namespace, slug, version, userId, userNsRoles, auditContext, tokenCapabilities);
        }
        return skillLifecycleAppService.confirmPublish(
                namespace,
                slug,
                version,
                userId,
                userNsRoles,
                auditContext);
    }
}
