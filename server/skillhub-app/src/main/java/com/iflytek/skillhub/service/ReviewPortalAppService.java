package com.iflytek.skillhub.service;

import com.iflytek.skillhub.auth.rbac.RbacService;
import com.iflytek.skillhub.domain.audit.AuditDetail;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.review.ReviewService;
import com.iflytek.skillhub.domain.review.ReviewTask;
import com.iflytek.skillhub.domain.review.ReviewOriginType;
import com.iflytek.skillhub.domain.review.ReviewTaskRepository;
import com.iflytek.skillhub.domain.review.ReviewTaskStatus;
import com.iflytek.skillhub.domain.review.ReviewSubjectType;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.domain.suite.SkillSuiteActionContext;
import com.iflytek.skillhub.domain.suite.SkillSuiteLifecycleService;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.dto.ReviewProgressPageResponse;
import com.iflytek.skillhub.dto.ReviewTaskResponse;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.GovernanceQueryRepository;
import com.iflytek.skillhub.repository.ReviewProgressQueryRepository;
import com.iflytek.skillhub.repository.ReviewQueueQueryRepository;
import com.iflytek.skillhub.domain.review.ReviewPermissionChecker;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReviewPortalAppService {

    private final ReviewQueueQueryRepository reviewQueueQueryRepository;
    private final ReviewPermissionChecker reviewPermissionChecker;

    private final ReviewService reviewService;
    private final ReviewTaskRepository reviewTaskRepository;
    private final NamespaceRepository namespaceRepository;
    private final GovernanceQueryRepository governanceQueryRepository;
    private final ReviewProgressQueryRepository reviewProgressQueryRepository;
    private final RbacService rbacService;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final SkillSuiteLifecycleService suiteLifecycleService;

    public ReviewPortalAppService(ReviewService reviewService,
                                  ReviewTaskRepository reviewTaskRepository,
                                  NamespaceRepository namespaceRepository,
                                  GovernanceQueryRepository governanceQueryRepository,
                                  ReviewProgressQueryRepository reviewProgressQueryRepository,
                                  RbacService rbacService,
                                  AuditLogService auditLogService,
                                  RequestIdAccessor requestIdAccessor,
                                  SkillSuiteLifecycleService suiteLifecycleService,
                                  ReviewQueueQueryRepository reviewQueueQueryRepository,
                                  ReviewPermissionChecker reviewPermissionChecker) {
        this.reviewService = reviewService;
        this.reviewTaskRepository = reviewTaskRepository;
        this.namespaceRepository = namespaceRepository;
        this.governanceQueryRepository = governanceQueryRepository;
        this.reviewProgressQueryRepository = reviewProgressQueryRepository;
        this.rbacService = rbacService;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
        this.suiteLifecycleService = suiteLifecycleService;
        this.reviewQueueQueryRepository = reviewQueueQueryRepository;
        this.reviewPermissionChecker = reviewPermissionChecker;
    }

    @Transactional
    public ReviewTaskResponse submitReview(Long skillVersionId,
                                           String userId,
                                           Map<Long, NamespaceRole> userNsRoles,
                                           AuditRequestContext auditContext) {
        ReviewTask task = reviewService.submitReview(
                skillVersionId,
                userId,
                normalizeRoles(userNsRoles),
                platformRoles(userId)
        );
        recordAudit("REVIEW_SUBMIT", userId, task.getId(), auditContext, AuditDetail.of("skillVersionId", skillVersionId));
        return governanceQueryRepository.getReviewTaskResponse(task);
    }

    @Transactional
    public ReviewTaskResponse approveReview(Long reviewTaskId,
                                            String comment,
                                            String userId,
                                            Map<Long, NamespaceRole> userNsRoles,
                                            AuditRequestContext auditContext) {
        ReviewTask existing = findReview(reviewTaskId);
        if (existing.getSubjectType() == ReviewSubjectType.SUITE_VERSION) {
            ReviewTask task = suiteLifecycleService.approveReview(
                    reviewTaskId, comment, suiteContext(userId, userNsRoles, auditContext));
            return governanceQueryRepository.getReviewTaskResponse(task);
        }
        ReviewTask task = reviewService.approveReview(
                reviewTaskId,
                userId,
                comment,
                normalizeRoles(userNsRoles),
                platformRoles(userId)
        );
        recordAudit("REVIEW_APPROVE", userId, task.getId(), auditContext, detailWithComment(comment));
        return governanceQueryRepository.getReviewTaskResponse(task);
    }

    @Transactional
    public ReviewTaskResponse rejectReview(Long reviewTaskId,
                                           String comment,
                                           String userId,
                                           Map<Long, NamespaceRole> userNsRoles,
                                           AuditRequestContext auditContext) {
        ReviewTask existing = findReview(reviewTaskId);
        if (existing.getSubjectType() == ReviewSubjectType.SUITE_VERSION) {
            ReviewTask task = suiteLifecycleService.rejectReview(
                    reviewTaskId, comment, suiteContext(userId, userNsRoles, auditContext));
            return governanceQueryRepository.getReviewTaskResponse(task);
        }
        ReviewTask task = reviewService.rejectReview(
                reviewTaskId,
                userId,
                comment,
                normalizeRoles(userNsRoles),
                platformRoles(userId)
        );
        recordAudit("REVIEW_REJECT", userId, task.getId(), auditContext, detailWithComment(comment));
        return governanceQueryRepository.getReviewTaskResponse(task);
    }

    @Transactional
    public void withdrawReview(Long reviewTaskId,
                               String userId,
                               Map<Long, NamespaceRole> userNsRoles,
                               AuditRequestContext auditContext) {
        ReviewTask task = findReview(reviewTaskId);
        if (task.getSubjectType() == ReviewSubjectType.SUITE_VERSION) {
            suiteLifecycleService.withdrawReview(
                    reviewTaskId, suiteContext(userId, userNsRoles, auditContext));
            return;
        }
        if (task.getSubjectType() == ReviewSubjectType.SKILL_METADATA) {
            reviewService.withdrawMetadata(task, userId, platformRoles(userId));
        } else { reviewService.withdrawReview(task.getSkillVersionId(), userId, platformRoles(userId)); }
        recordAudit(
                "REVIEW_WITHDRAW",
                userId,
                reviewTaskId,
                auditContext,
                AuditDetail.of("skillVersionId", task.getSkillVersionId())
        );
    }

    public PageResponse<ReviewTaskResponse> listReviews(String status,
                                                        Long namespaceId,
                                                        int page,
                                                        int size,
                                                        String sortDirection,
                                                        String userId,
                                                        Map<Long, NamespaceRole> userNsRoles) {
        return listReviewsByOrigin(status, namespaceId, page, size, sortDirection,
                userId, userNsRoles, ReviewOriginType.USER);
    }

    @Transactional(readOnly = true)
    public List<com.iflytek.skillhub.dto.ReviewScopeResponse> listReviewScopes(
            String userId, Map<Long, NamespaceRole> userNsRoles) {
        boolean platformReviewer = hasPlatformReviewRole(platformRoles(userId));
        Map<Long, NamespaceRole> roles = normalizeRoles(userNsRoles);
        List<Long> managed = roles.entrySet().stream()
                .filter(entry -> entry.getValue() == NamespaceRole.OWNER || entry.getValue() == NamespaceRole.ADMIN)
                .map(Map.Entry::getKey).toList();
        if (!platformReviewer && managed.isEmpty()) throw new DomainForbiddenException("review.no_permission");
        List<Namespace> namespaces = platformReviewer ? namespaceRepository.findAll()
                : namespaceRepository.findByIdIn(managed);
        return namespaces.stream()
                .filter(namespace -> platformReviewer || namespace.getType() == com.iflytek.skillhub.domain.namespace.NamespaceType.TEAM)
                .sorted(java.util.Comparator.comparing(Namespace::getSlug))
                .map(namespace -> new com.iflytek.skillhub.dto.ReviewScopeResponse(
                        namespace.getId(), namespace.getSlug(), namespace.getDisplayName())).toList();
    }

    public PageResponse<ReviewTaskResponse> listReviewQueue(String status, Long namespaceId,
            String query, String reviewKind, String originType, String scanVerdict, int page, int size,
            String sortDirection, String userId, Map<Long, NamespaceRole> userNsRoles) {
        String normalizedStatus = normalizeFilter(status, Set.of("PENDING", "APPROVED", "REJECTED", "SUPERSEDED"));
        String normalizedOrigin = normalizeFilter(originType, Set.of("USER", "GITHUB_SYNC"));
        String normalizedKind = normalizeFilter(reviewKind, Set.of("FIRST_PUBLISH", "VERSION_UPDATE",
                "SUITE_PUBLISH", "VISIBILITY_CHANGE", "AVATAR_CHANGE"));
        if (page < 0 || size < 1 || size > 100 || query != null && query.length() > 200) {
            throw new DomainBadRequestException("error.review.queue.invalidFilter");
        }
        Map<Long, NamespaceRole> roles = normalizeRoles(userNsRoles);
        Set<String> platform = platformRoles(userId);
        boolean platformReviewer = hasPlatformReviewRole(platform);
        Set<Long> managed = roles.entrySet().stream()
                .filter(entry -> entry.getValue() == NamespaceRole.OWNER || entry.getValue() == NamespaceRole.ADMIN)
                .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet());
        if (!platformReviewer && managed.isEmpty()) throw new DomainForbiddenException("review.no_permission");
        if (namespaceId != null) {
            Namespace namespace = namespaceRepository.findById(namespaceId)
                    .orElseThrow(() -> new DomainNotFoundException("namespace.not_found", namespaceId));
            if (!reviewService.canReviewNamespace(new ReviewTask(0L, namespaceId, userId), userId,
                    namespace.getType(), roles, platform)) throw new DomainForbiddenException("review.no_permission");
        }
        Sort.Direction direction;
        try { direction = Sort.Direction.fromString(sortDirection); }
        catch (IllegalArgumentException exception) {
            throw new DomainBadRequestException("error.review.queue.invalidFilter");
        }
        Pageable pageable = PageRequest.of(page, size, Sort.by(direction, "submittedAt").and(Sort.by(direction, "id")));
        Page<ReviewQueueQueryRepository.Entry> result = reviewQueueQueryRepository.list(
                new ReviewQueueQueryRepository.Filter(normalizedStatus,
                        namespaceId, query == null ? "" : query, normalizedKind, normalizedOrigin,
                        normalizeFilter(scanVerdict, Set.of("SAFE", "SUSPICIOUS", "DANGEROUS", "BLOCKED"))),
                platformReviewer, managed, pageable);
        List<ReviewTaskResponse> responses = governanceQueryRepository.getReviewTaskResponses(
                result.getContent().stream().map(ReviewQueueQueryRepository.Entry::task).toList());
        List<ReviewTaskResponse> entries = java.util.stream.IntStream.range(0, responses.size())
                .mapToObj(index -> responses.get(index).withPresentation(result.getContent().get(index).displayName(),
                        result.getContent().get(index).summary(), result.getContent().get(index).reviewKind(),
                        result.getContent().get(index).scanVerdict())).toList();
        return new PageResponse<>(entries, result.getTotalElements(), result.getNumber(), result.getSize());
    }

    private String normalizeFilter(String value, Set<String> allowed) {
        if (value == null || value.isBlank() || "ALL".equalsIgnoreCase(value)) return null;
        String normalized = value.strip().toUpperCase(java.util.Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new DomainBadRequestException("error.review.queue.invalidFilter");
        }
        return normalized;
    }

    public PageResponse<ReviewTaskResponse> listSyncReviews(String status,
                                                            Long namespaceId,
                                                            int page,
                                                            int size,
                                                            String sortDirection,
                                                            String userId,
                                                            Map<Long, NamespaceRole> userNsRoles) {
        return listReviewsByOrigin(status, namespaceId, page, size, sortDirection,
                userId, userNsRoles, ReviewOriginType.GITHUB_SYNC);
    }

    private PageResponse<ReviewTaskResponse> listReviewsByOrigin(String status,
                                                                 Long namespaceId,
                                                                 int page,
                                                                 int size,
                                                                 String sortDirection,
                                                                 String userId,
                                                                 Map<Long, NamespaceRole> userNsRoles,
                                                                 ReviewOriginType originType) {
        ReviewTaskStatus reviewStatus = ReviewTaskStatus.valueOf(status.toUpperCase());
        Map<Long, NamespaceRole> namespaceRoles = normalizeRoles(userNsRoles);
        Set<String> platformRoles = platformRoles(userId);
        Pageable pageable = buildReviewPageable(reviewStatus, page, size, sortDirection);

        Page<ReviewTask> tasks;
        if (namespaceId != null) {
            Namespace namespace = namespaceRepository.findById(namespaceId)
                    .orElseThrow(() -> new DomainNotFoundException("namespace.not_found", namespaceId));
            ReviewTask probe = new ReviewTask(0L, namespaceId, userId);
            if (!reviewService.canReviewNamespace(
                    probe,
                    userId,
                    namespace.getType(),
                    namespaceRoles,
                    platformRoles)) {
                throw new DomainForbiddenException("review.no_permission");
            }
            tasks = originType == ReviewOriginType.USER
                    ? reviewTaskRepository.findByNamespaceIdAndStatus(namespaceId, reviewStatus, pageable)
                    : reviewTaskRepository.findByNamespaceIdAndOriginTypeAndStatus(
                            namespaceId, originType, reviewStatus, pageable);
        } else {
            if (!hasPlatformReviewRole(platformRoles)) {
                throw new DomainForbiddenException("review.no_permission");
            }
            tasks = originType == ReviewOriginType.USER
                    ? reviewTaskRepository.findByStatus(reviewStatus, pageable)
                    : reviewTaskRepository.findByOriginTypeAndStatus(originType, reviewStatus, pageable);
        }

        List<ReviewTask> visibleItems = tasks.getContent().stream()
                .filter(task -> canViewReview(task, userId, namespaceRoles))
                .toList();

        return PageResponse.from(new PageImpl<>(
                governanceQueryRepository.getReviewTaskResponses(visibleItems),
                tasks.getPageable(),
                tasks.getTotalElements()
        ));
    }

    public PageResponse<ReviewTaskResponse> listPendingReviews(Long namespaceId,
                                                               int page,
                                                               int size,
                                                               String userId,
                                                               Map<Long, NamespaceRole> userNsRoles) {
        Namespace namespace = namespaceRepository.findById(namespaceId)
                .orElseThrow(() -> new DomainNotFoundException("namespace.not_found", namespaceId));
        ReviewTask probe = new ReviewTask(0L, namespaceId, userId);
        if (!reviewService.canReviewNamespace(
                probe,
                userId,
                namespace.getType(),
                normalizeRoles(userNsRoles),
                platformRoles(userId))) {
            throw new DomainForbiddenException("review.no_permission");
        }

        Page<ReviewTask> tasks = reviewTaskRepository.findByNamespaceIdAndStatus(
                namespaceId, ReviewTaskStatus.PENDING, PageRequest.of(page, size));
        return PageResponse.from(new PageImpl<>(
                governanceQueryRepository.getReviewTaskResponses(tasks.getContent()),
                tasks.getPageable(),
                tasks.getTotalElements()
        ));
    }

    private Pageable buildReviewPageable(ReviewTaskStatus reviewStatus, int page, int size, String sortDirection) {
        Sort.Direction direction = Sort.Direction.fromOptionalString(sortDirection).orElse(Sort.Direction.DESC);
        String primaryField = reviewStatus == ReviewTaskStatus.PENDING ? "submittedAt" : "reviewedAt";
        return PageRequest.of(
                page,
                size,
                Sort.by(
                        new Sort.Order(direction, primaryField),
                        new Sort.Order(direction, "id")
                )
        );
    }

    public PageResponse<ReviewTaskResponse> listMySubmissions(int page, int size, String userId) {
        Page<ReviewTask> tasks = reviewTaskRepository.findBySubmittedByAndStatus(
                userId, ReviewTaskStatus.PENDING, PageRequest.of(page, size));
        return PageResponse.from(new PageImpl<>(
                governanceQueryRepository.getReviewTaskResponses(tasks.getContent()),
                tasks.getPageable(),
                tasks.getTotalElements()
        ));
    }

    public ReviewProgressPageResponse listMyProgress(
            String subjectType,
            String status,
            String query,
            int page,
            int size,
            String userId) {
        ReviewSubjectType reviewSubjectType = subjectType == null || subjectType.isBlank()
                ? null
                : ReviewSubjectType.valueOf(subjectType.toUpperCase(java.util.Locale.ROOT));
        ReviewTaskStatus reviewStatus = status == null || status.isBlank()
                ? null
                : ReviewTaskStatus.valueOf(status.toUpperCase(java.util.Locale.ROOT));
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        return reviewProgressQueryRepository.findMyProgress(
                userId,
                reviewSubjectType,
                reviewStatus,
                query != null ? query : "",
                safePage,
                safeSize
        );
    }

    public List<ReviewTaskResponse> listMyAttempts(Long reviewTaskId,
                                                   String userId,
                                                   Map<Long, NamespaceRole> userNsRoles) {
        ReviewTask anchor = reviewTaskRepository.findById(reviewTaskId)
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", reviewTaskId));
        // Same rule as the detail route: a departed TEAM submitter keeps no read access to the attempt history.
        if (!canViewReview(anchor, userId, normalizeRoles(userNsRoles))) {
            throw new DomainForbiddenException("review.no_permission");
        }

        List<ReviewTask> attempts = anchor.getSubjectType() != null && anchor.getSubjectType() != ReviewSubjectType.SKILL_VERSION
                ? reviewTaskRepository
                .findBySubmittedByAndSubjectTypeAndSubjectIdAndSubjectVersionOrderBySubmittedAtDescIdDesc(
                        userId, anchor.getSubjectType(),
                        anchor.getSubjectId(), anchor.getSubjectVersion())
                : reviewTaskRepository
                .findBySubmittedByAndSkillIdAndSkillVersionOrderBySubmittedAtDescIdDesc(
                        userId, anchor.getSkillId(), anchor.getSkillVersion());
        return governanceQueryRepository.getReviewTaskResponses(attempts);
    }

    public List<ReviewTaskResponse> listReviewAttempts(
            Long reviewTaskId,
            String userId,
            Map<Long, NamespaceRole> userNsRoles) {
        ReviewTask anchor = reviewTaskRepository.findById(reviewTaskId)
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", reviewTaskId));
        Namespace namespace = namespaceRepository.findById(anchor.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException(
                        "namespace.not_found", anchor.getNamespaceId()));
        if (!reviewService.canReviewNamespace(
                anchor,
                userId,
                namespace.getType(),
                normalizeRoles(userNsRoles),
                platformRoles(userId))) {
            throw new DomainForbiddenException("review.no_permission");
        }

        List<ReviewTask> attempts = anchor.getSubjectType() != null && anchor.getSubjectType() != ReviewSubjectType.SKILL_VERSION
                ? reviewTaskRepository
                .findBySubjectTypeAndSubjectIdAndSubjectVersionOrderBySubmittedAtDescIdDesc(
                        anchor.getSubjectType(),
                        anchor.getSubjectId(), anchor.getSubjectVersion())
                : reviewTaskRepository
                .findBySkillIdAndSkillVersionOrderBySubmittedAtDescIdDesc(
                        anchor.getSkillId(), anchor.getSkillVersion());
        return governanceQueryRepository.getReviewTaskResponses(attempts);
    }

    public ReviewTaskResponse getReviewDetail(Long reviewTaskId,
                                              String userId,
                                              Map<Long, NamespaceRole> userNsRoles) {
        ReviewTask task = reviewTaskRepository.findById(reviewTaskId)
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", reviewTaskId));
        Namespace namespace = namespaceRepository.findById(task.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("namespace.not_found", task.getNamespaceId()));
        if (!reviewService.canViewReview(
                task,
                userId,
                namespace.getType(),
                normalizeRoles(userNsRoles),
                platformRoles(userId))) {
            throw new DomainForbiddenException("review.no_permission");
        }
        return governanceQueryRepository.getReviewTaskResponse(task).withReviewPermission(
                reviewPermissionChecker.canReview(task, userId, namespace.getType(), normalizeRoles(userNsRoles), platformRoles(userId)));
    }

    private boolean canViewReview(ReviewTask task, String userId, Map<Long, NamespaceRole> namespaceRoles) {
        Namespace namespace = namespaceRepository.findById(task.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("namespace.not_found", task.getNamespaceId()));
        return reviewService.canViewReview(
                task,
                userId,
                namespace.getType(),
                namespaceRoles,
                platformRoles(userId)
        );
    }

    private Set<String> platformRoles(String userId) {
        return rbacService.getUserRoleCodes(userId);
    }

    private ReviewTask findReview(Long reviewTaskId) {
        return reviewTaskRepository.findById(reviewTaskId)
                .orElseThrow(() -> new DomainNotFoundException("review_task.not_found", reviewTaskId));
    }

    private SkillSuiteActionContext suiteContext(
            String userId,
            Map<Long, NamespaceRole> userNsRoles,
            AuditRequestContext auditContext
    ) {
        return new SkillSuiteActionContext(
                userId, normalizeRoles(userNsRoles), platformRoles(userId), requestIdAccessor.current(),
                auditContext != null ? auditContext.clientIp() : null,
                auditContext != null ? auditContext.userAgent() : null);
    }

    private boolean hasPlatformReviewRole(Set<String> platformRoles) {
        return platformRoles.contains("SKILL_ADMIN")
                || platformRoles.contains("SUPER_ADMIN");
    }

    private Map<Long, NamespaceRole> normalizeRoles(Map<Long, NamespaceRole> userNsRoles) {
        return userNsRoles != null ? userNsRoles : Map.of();
    }

    private void recordAudit(String action,
                             String userId,
                             Long targetId,
                             AuditRequestContext auditContext,
                             String detailJson) {
        auditLogService.record(
                userId,
                action,
                "REVIEW_TASK",
                targetId,
                requestIdAccessor.current(),
                auditContext != null ? auditContext.clientIp() : null,
                auditContext != null ? auditContext.userAgent() : null,
                detailJson
        );
    }

    private String detailWithComment(String comment) {
        if (comment == null || comment.isBlank()) {
            return null;
        }
        return AuditDetail.of("comment", comment);
    }
}
