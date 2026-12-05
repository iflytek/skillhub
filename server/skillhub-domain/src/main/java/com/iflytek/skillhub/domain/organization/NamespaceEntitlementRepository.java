package com.iflytek.skillhub.domain.organization;

import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Persistence port for explicit directory-group to Namespace entitlement policy. */
public interface NamespaceEntitlementRepository {

    record Mapping(
            String id,
            String organizationId,
            String connectionId,
            String externalGroupId,
            Long namespaceId,
            NamespaceRole namespaceRole,
            NamespaceEntitlementMappingStatus status,
            long revision,
            String createdBy,
            String updatedBy,
            Instant createdAt,
            Instant updatedAt
    ) {}

    record Grant(
            String id,
            String organizationId,
            String mappingId,
            String connectionId,
            String externalGroupId,
            Long namespaceId,
            String userId,
            NamespaceRole namespaceRole,
            NamespaceEntitlementGrantStatus status,
            long revision,
            Instant createdAt,
            Instant updatedAt
    ) {}

    record Run(
            String id,
            String organizationId,
            String mappingId,
            String status,
            long mappingRevision,
            String sourceRevision,
            long namespaceRevision,
            String changes,
            String result,
            String errorCode,
            Instant expiresAt,
            String createdBy,
            Instant createdAt,
            Instant appliedAt
    ) {}

    record UserGrant(Long namespaceId, NamespaceRole role) {}

    record Approval(String membershipId, long membershipVersion, long connectionVersion) {}

    record BoundApproval(String mappingId, String connectionId, String externalGroupId, Long namespaceId,
                         NamespaceRole role, String runId, String approvedBy) {}

    List<Approval> findApprovalsByMapping(String mappingId);

    boolean approveMembership(Mapping mapping, String groupId, Approval approval, String runId, String actor);

    void removeApproval(String mappingId, String membershipId);

    void lockApprovalSource(String organizationId, String membershipId);

    List<BoundApproval> findClaimableApprovals(String organizationId, String membershipId, String userId);

    List<Mapping> listMappings(String organizationId);

    Optional<Mapping> findMapping(String organizationId, String mappingId);

    Optional<Mapping> findMappingForUpdate(String organizationId, String mappingId);

    Optional<Mapping> findMappingByGroup(
            String organizationId, String connectionId, String externalGroupId, Long namespaceId);

    Mapping insertMapping(
            String id, String organizationId, String connectionId, String externalGroupId,
            Long namespaceId, NamespaceRole role, String actor, Instant now);

    Mapping updateMappingRole(
            String organizationId, String mappingId, NamespaceRole role,
            String actor, Instant now);

    Mapping reactivateMapping(
            String organizationId, String mappingId, NamespaceRole role,
            String actor, Instant now);

    Mapping changeMappingStatus(
            String organizationId, String mappingId, NamespaceEntitlementMappingStatus status,
            String actor, Instant now);

    List<Grant> findActiveGrantsByMapping(String mappingId);

    List<UserGrant> findActiveUserGrants(String userId);

    Grant upsertGrant(
            String id, String organizationId, String mappingId, String connectionId,
            String externalGroupId, Long namespaceId, String userId, NamespaceRole role, Instant now);

    void revokeGrant(String mappingId, String userId, Instant now);

    long namespaceRevision(Long namespaceId);

    Run insertRun(
            String id, String organizationId, String mappingId, String status,
            long mappingRevision, String sourceRevision, long namespaceRevision,
            String changes, String result, String errorCode, Instant expiresAt,
            String actor, Instant now);

    void updateRun(
            String organizationId, String mappingId, String runId,
            String status, String result, String errorCode, Instant appliedAt);

    Optional<Run> findRun(String organizationId, String mappingId, String runId);

    List<Run> listRuns(String organizationId, String mappingId);

    String latestRunStatus(String organizationId, String mappingId, long mappingRevision);
}
