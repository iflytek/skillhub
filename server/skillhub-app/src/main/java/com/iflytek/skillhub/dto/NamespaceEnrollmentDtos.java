package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Transport types shared by organization and deployment enrollment management. */
public final class NamespaceEnrollmentDtos {
    private NamespaceEnrollmentDtos() {}

    public enum Audience { ORGANIZATION, EXTERNAL_SOURCES, ALL_ACCOUNTS }
    public enum PolicyStatus { DRAFT, ACTIVE, PAUSED, ARCHIVED }
    public enum ImpactAction { UPDATE, ARCHIVE }
    public enum Selection { ALL, SELECTED, REPLACEMENT }
    public enum ItemStatus { PENDING, GRANTED, EXISTING_ACCESS, REAPPROVAL_REQUIRED, SKIPPED, FAILED }
    public enum RunStatus { PENDING, RUNNING, COMPLETED, STOPPED }
    public enum SourceKind { PUBLIC, ENTERPRISE }
    public enum GrantStatus { EFFECTIVE, SUSPENDED, REVOKED }
    public enum EnrollmentOrigin { AUTOMATIC, BACKFILL }
    public enum GrantSource { DEFAULT_ENROLLMENT }

    public record NamespaceEnrollmentTargetResponse(long id, String slug, String displayName) {}
    public record NamespaceEnrollmentSourceResponse(String id, String label, SourceKind kind) {}
    public record NamespaceEnrollmentPolicyResponse(
            long id, long version, Audience audience, String organizationId, PolicyStatus status,
            List<NamespaceEnrollmentTargetResponse> targets, List<NamespaceEnrollmentSourceResponse> sources,
            boolean enabled, boolean manageable,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long predecessorPolicyId,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long predecessorPolicyVersion) {}
    public record NamespaceEnrollmentPolicyListResponse(boolean enabled, List<NamespaceEnrollmentPolicyResponse> policies) {}
    public record NamespaceEnrollmentTargetPageResponse(List<NamespaceEnrollmentTargetResponse> items, long total) {}

    public record NamespaceEnrollmentCreatePolicyRequest(
            @NotNull Audience audience, @NotEmpty @Size(max = 50) List<@NotNull @Positive Long> targetNamespaceIds,
            @Size(max = 50) List<@NotBlank @Size(max = 256) String> sourceIds,
            @Size(max = 32) String role, boolean confirmAllAccounts,
            @Positive Long predecessorPolicyId, @Positive Long predecessorPolicyVersion) {}
    public record NamespaceEnrollmentVersionRequest(@Positive long version) {}
    public record NamespaceEnrollmentImpactRequest(
            @Positive long version, @NotNull ImpactAction action,
            @Size(max = 50) List<@NotNull @Positive Long> targetNamespaceIds,
            @Size(max = 50) List<@NotBlank @Size(max = 256) String> sourceIds) {}
    public record NamespaceEnrollmentImpactResponse(
            UUID previewId, long version, ImpactAction action, Instant expiresAt,
            long affectedAccounts, long affectedGrants, GrantSource source) {}
    public record NamespaceEnrollmentImpactConfirmRequest(@Positive long version, @NotNull UUID previewId, boolean confirmed) {}

    public record NamespaceEnrollmentBackfillPreviewRequest(
            @Positive long version, @NotNull Selection selection,
            @Size(max = 100) List<@NotBlank @Size(max = 128) String> userIds) {}
    public record NamespaceEnrollmentBackfillConfirmRequest(
            boolean confirmed, @Size(max = 100) List<@NotBlank @Size(max = 128) String> reapprovedUserIds) {}
    public record NamespaceEnrollmentBackfillItemResponse(
            String userId, String username, long namespaceId, ItemStatus status, String reason) {}
    public record NamespaceEnrollmentBackfillPreviewResponse(
            UUID id, long version, Selection selection, Instant expiresAt,
            List<NamespaceEnrollmentBackfillItemResponse> items, long total, Map<ItemStatus, Long> statusCounts,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long predecessorPolicyId,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long predecessorPolicyVersion) {}
    public record NamespaceEnrollmentBackfillRunResponse(
            String id, long version, RunStatus status, boolean retryable, long failedItems,
            List<NamespaceEnrollmentBackfillItemResponse> items, long total) {}
    public record NamespaceEnrollmentRunSummaryResponse(
            String id, long version, RunStatus status, Instant createdAt, Instant updatedAt, String actorId,
            boolean retryable, long failedItems) {}
    public record NamespaceEnrollmentRunPageResponse(List<NamespaceEnrollmentRunSummaryResponse> items, long total) {}

    public record NamespaceEnrollmentGrantResponse(
            long id, long policyId, String userId, long namespaceId, long version, long policyVersion,
            GrantSource source, EnrollmentOrigin origin,
            GrantStatus status, Instant createdAt, Instant revokedAt) {}
    public record NamespaceEnrollmentGrantPageResponse(List<NamespaceEnrollmentGrantResponse> items, long total) {}
    public record NamespaceEnrollmentMemberAccessResponse(
            long namespaceId, String userId, String manualRole, String directoryRole,
            List<NamespaceEnrollmentGrantResponse> grants) {}
    public record NamespaceEnrollmentWorkResponse(
            long id, String userId, long namespaceId, long version, String status, String reason, int attempts, boolean retryable) {}
    public record NamespaceEnrollmentWorkPageResponse(List<NamespaceEnrollmentWorkResponse> items, long total) {}
    public record NamespaceEnrollmentAuditResponse(long id, String action, String result, String actorId, Instant createdAt, String detail) {}
    public record NamespaceEnrollmentAuditPageResponse(List<NamespaceEnrollmentAuditResponse> items, long total) {}
}
