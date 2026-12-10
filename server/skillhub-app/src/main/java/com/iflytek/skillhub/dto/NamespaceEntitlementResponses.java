package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementMappingStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

public final class NamespaceEntitlementResponses {
    private NamespaceEntitlementResponses() {}

    public enum ChangeAction { ADD, UPDATE, REMOVE }

    public record EntitlementIndex(
            boolean manageable,
            List<EntitlementMapping> mappings,
            List<EntitlementConnection> connections,
            List<EntitlementNamespace> namespaces,
            int candidateLimit,
            boolean groupCandidatesTruncated,
            boolean namespaceCandidatesTruncated
    ) {}

    public record EntitlementMapping(
            String id,
            String connectionId,
            String connectionProtocol,
            String externalGroupId,
            String groupDisplayName,
            Long namespaceId,
            String namespaceSlug,
            String namespaceDisplayName,
            NamespaceRole namespaceRole,
            NamespaceEntitlementMappingStatus status,
            long revision,
            String latestRunStatus,
            boolean manageable,
            Instant createdAt,
            Instant updatedAt
    ) {}

    public record EntitlementConnection(
            String id,
            String protocol,
            List<EntitlementGroup> groups
    ) {}

    public record EntitlementGroup(
            String externalId,
            String displayName,
            int memberCount
    ) {}

    public record EntitlementNamespace(
            Long id,
            String slug,
            String displayName,
            boolean canGrantOwner
    ) {}

    public record EntitlementMappingRequest(
            @NotBlank @Size(max = 64) String connectionId,
            @NotBlank @Size(max = 256) String externalGroupId,
            @NotNull Long namespaceId,
            @NotNull NamespaceRole namespaceRole
    ) {}

    public record EntitlementMappingUpdateRequest(
            @NotNull Long namespaceId,
            @NotNull NamespaceRole namespaceRole
    ) {}

    public record EntitlementChange(
            ChangeAction action,
            @Schema(nullable = true, description = "Platform account ID for an effective grant change") String userId,
            @JsonInclude(JsonInclude.Include.NON_NULL)
            @Schema(description = "Organization membership ID for a first-login approval change") String membershipId,
            String displayName,
            Long namespaceId,
            NamespaceRole namespaceRole
    ) {}

    public record EntitlementRun(
            String id,
            String mappingId,
            String status,
            long mappingRevision,
            String sourceRevision,
            long namespaceRevision,
            List<EntitlementChange> changes,
            String errorCode,
            Instant expiresAt,
            Instant createdAt,
            Instant appliedAt
    ) {}
}
