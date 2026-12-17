package com.iflytek.skillhub.service.organization;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_NAMESPACE_ENTITLEMENTS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_DIRECTORY_CONNECTIONS;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.federation.association.DirectoryMembershipBindingEvent;
import com.iflytek.skillhub.auth.rbac.RbacService;
import com.iflytek.skillhub.config.DirectoryProvisioningProperties;
import com.iflytek.skillhub.config.DirectoryPullProperties;
import com.iflytek.skillhub.config.FeishuDirectoryProperties;
import com.iflytek.skillhub.domain.audit.AuditDetail;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.namespace.NamespaceStatus;
import com.iflytek.skillhub.domain.namespace.NamespaceType;
import com.iflytek.skillhub.domain.organization.DirectoryConnection;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionRepository;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionStatus;
import com.iflytek.skillhub.domain.organization.DirectoryGroup;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Filter;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.organization.DirectoryReconciliationRepository;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementMappingStatus;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementRepository;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementRepository.Approval;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementRepository.BoundApproval;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementRepository.Grant;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementRepository.Mapping;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementRepository.Run;
import com.iflytek.skillhub.domain.organization.Organization;
import com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationPolicy;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationRole;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.domain.shared.exception.LocalizedDomainException;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.ChangeAction;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.EntitlementChange;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.EntitlementConnection;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.EntitlementGroup;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.EntitlementIndex;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.EntitlementMapping;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.EntitlementMappingRequest;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.EntitlementMappingUpdateRequest;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.EntitlementNamespace;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.EntitlementRun;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.service.directory.LdapSyncService;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Projects explicitly mapped directory groups into source-owned Namespace grants.
 * Manual namespace membership remains an independent authority.
 */
@Service
public class NamespaceEntitlementAppService {

    private static final Duration PREVIEW_LIFETIME = Duration.ofMinutes(15);
    private static final int CANDIDATE_LIMIT = 200;
    private static final TypeReference<List<EntitlementChange>> CHANGES =
            new TypeReference<>() {};

    private final RbacService rbac;
    private final OrganizationAuthorizationService authorization;
    private final OrganizationAuthorizationPolicy policy;
    private final OrganizationRepository organizations;
    private final UserAccountRepository users;
    private final DirectoryConnectionRepository connections;
    private final DirectoryGroupRepository groups;
    private final DirectoryReconciliationRepository reconciliationSources;
    private final DirectoryProvisioningProperties directorySettings;
    private final FeishuDirectoryProperties feishuSettings;
    private final DirectoryPullProperties pullSettings;
    private final ObjectProvider<LdapSyncService> ldapSync;
    private final OrganizationMembershipRepository memberships;
    private final NamespaceRepository namespaces;
    private final NamespaceAccessService namespaceAccess;
    private final NamespaceEntitlementRepository entitlements;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final PlatformTransactionManager transactionManager;
    private final EntityManager entityManager;
    private final ObjectMapper mapper;
    private final Clock clock;

    public NamespaceEntitlementAppService(
            RbacService rbac,
            OrganizationAuthorizationService authorization,
            OrganizationAuthorizationPolicy policy,
            OrganizationRepository organizations,
            UserAccountRepository users,
            DirectoryConnectionRepository connections,
            DirectoryGroupRepository groups,
            DirectoryReconciliationRepository reconciliationSources,
            DirectoryProvisioningProperties directorySettings,
            FeishuDirectoryProperties feishuSettings,
            DirectoryPullProperties pullSettings,
            ObjectProvider<LdapSyncService> ldapSync,
            OrganizationMembershipRepository memberships,
            NamespaceRepository namespaces,
            NamespaceAccessService namespaceAccess,
            NamespaceEntitlementRepository entitlements,
            AuditLogService audit,
            RequestIdAccessor requestIds,
            PlatformTransactionManager transactionManager,
            EntityManager entityManager,
            ObjectMapper mapper,
            Clock clock
    ) {
        this.rbac = rbac;
        this.authorization = authorization;
        this.policy = policy;
        this.organizations = organizations;
        this.users = users;
        this.connections = connections;
        this.groups = groups;
        this.reconciliationSources = reconciliationSources;
        this.directorySettings = directorySettings;
        this.feishuSettings = feishuSettings;
        this.pullSettings = pullSettings;
        this.ldapSync = ldapSync;
        this.memberships = memberships;
        this.namespaces = namespaces;
        this.namespaceAccess = namespaceAccess;
        this.entitlements = entitlements;
        this.audit = audit;
        this.requestIds = requestIds;
        this.transactionManager = transactionManager;
        this.entityManager = entityManager;
        this.mapper = mapper;
        this.clock = clock;
    }

    public EntitlementIndex index(
            String organizationId,
            String actor,
            Map<Long, NamespaceRole> actorNamespaceRoles,
            Set<String> platformRoles
    ) {
        Set<OrganizationRole> orgRoles = requireOrganizationAuthority(
                organizationId, actor, VIEW_DIRECTORY_CONNECTIONS, platformRoles);
        boolean manageable = isSuperAdmin(platformRoles)
                || policy.isAllowed(orgRoles, MANAGE_NAMESPACE_ENTITLEMENTS);
        List<EntitlementMapping> mappings = entitlements.listMappings(organizationId).stream()
                .map(mapping -> mappingView(mapping, actorNamespaceRoles, platformRoles))
                .toList();
        CandidateConnections candidates = candidateConnections(organizationId);
        CandidateNamespaces candidateNamespaces =
                candidateNamespaces(actorNamespaceRoles, platformRoles);
        return new EntitlementIndex(
                manageable,
                mappings,
                candidates.connections(),
                candidateNamespaces.namespaces(),
                CANDIDATE_LIMIT,
                candidates.truncated(),
                candidateNamespaces.truncated());
    }

    public EntitlementMapping create(
            String organizationId,
            String actor,
            EntitlementMappingRequest request,
            Map<Long, NamespaceRole> actorNamespaceRoles,
            Set<String> platformRoles
    ) {
        requireOrganizationAuthority(
                organizationId, actor, MANAGE_NAMESPACE_ENTITLEMENTS, platformRoles);
        try {
            return inTransaction(() -> {
                entityManager.clear();
                FreshAuthority authority = lockFreshAuthority(organizationId, actor);
                DirectoryConnection connection = requireActiveConnection(
                        organizationId, request.connectionId());
                requireGroup(connection, request.externalGroupId());
                var existing = entitlements.findMappingByGroup(
                        organizationId, connection.getId(), request.externalGroupId(), request.namespaceId());
                if (existing.isPresent()) {
                    Mapping previous = lockMapping(organizationId, existing.get().id());
                    FreshNamespaces freshNamespaces = lockFreshNamespaces(
                            actor,
                            List.of(new NamespaceRequirement(previous.namespaceId(), request.namespaceRole())),
                            authority);
                    if (previous.status() != NamespaceEntitlementMappingStatus.ARCHIVED) {
                        throw new DomainConflictException("error.namespace.entitlement.mapping.duplicate");
                    }
                    Mapping restored = entitlements.reactivateMapping(
                            organizationId, previous.id(), request.namespaceRole(), actor, clock.instant());
                    record(actor, "NAMESPACE_ENTITLEMENT_MAPPING_REACTIVATED", organizationId, restored.id(),
                            detail(restored.connectionId(), restored.externalGroupId(), restored.namespaceId(),
                                    restored.namespaceRole()));
                    return mappingView(restored, freshNamespaces.roles(), authority.platformRoles());
                }
                FreshNamespaces freshNamespaces = lockFreshNamespaces(
                        actor,
                        List.of(new NamespaceRequirement(request.namespaceId(), request.namespaceRole())),
                        authority);
                Mapping mapping = entitlements.insertMapping(
                        UUID.randomUUID().toString(), organizationId, connection.getId(),
                        request.externalGroupId(), request.namespaceId(), request.namespaceRole(),
                        actor, clock.instant());
                record(actor, "NAMESPACE_ENTITLEMENT_MAPPING_CREATED", organizationId, mapping.id(),
                        detail(connection.getId(), request.externalGroupId(), request.namespaceId(),
                                request.namespaceRole()));
                return mappingView(mapping, freshNamespaces.roles(), authority.platformRoles());
            });
        } catch (DataIntegrityViolationException | EmptyResultDataAccessException duplicate) {
            throw new DomainConflictException("error.namespace.entitlement.mapping.duplicate");
        }
    }

    public EntitlementMapping update(
            String organizationId,
            String mappingId,
            String actor,
            EntitlementMappingUpdateRequest request,
            Map<Long, NamespaceRole> actorNamespaceRoles,
            Set<String> platformRoles
    ) {
        requireOrganizationAuthority(
                organizationId, actor, MANAGE_NAMESPACE_ENTITLEMENTS, platformRoles);
        try {
            return inTransaction(() -> {
                entityManager.clear();
                FreshAuthority authority = lockFreshAuthority(organizationId, actor);
                Mapping current = lockMapping(organizationId, mappingId);
                requireActiveMapping(current);
                FreshNamespaces freshNamespaces = lockFreshNamespaces(
                        actor,
                        List.of(new NamespaceRequirement(current.namespaceId(), current.namespaceRole()),
                                new NamespaceRequirement(request.namespaceId(), request.namespaceRole())),
                        authority);
                if (current.namespaceId().equals(request.namespaceId())
                        && current.namespaceRole() == request.namespaceRole()) {
                    return mappingView(current, freshNamespaces.roles(), authority.platformRoles());
                }
                List<Grant> grants = entitlements.findActiveGrantsByMapping(mappingId);
                List<EntitlementChange> changes = removals(current, grants);
                Instant now = clock.instant();
                if (current.namespaceId().equals(request.namespaceId())) {
                    for (Grant grant : grants) {
                        entitlements.revokeGrant(mappingId, grant.userId(), now);
                        record(actor, "NAMESPACE_ENTITLEMENT_REVOKED", organizationId, grant.userId(),
                                revocationDetail(grant));
                    }
                    Mapping updated = entitlements.updateMappingRole(
                            organizationId, mappingId, request.namespaceRole(), actor, now);
                    if (!changes.isEmpty()) {
                        Run run = entitlements.insertRun(
                                UUID.randomUUID().toString(), organizationId, mappingId, "APPLIED",
                                current.revision(), "mapping:UPDATED",
                                entitlements.namespaceRevision(current.namespaceId()),
                                encode(changes), summary(changes.size()), null, null, actor, now);
                        entitlements.updateRun(organizationId, mappingId, run.id(), "APPLIED",
                                summary(changes.size()), null, now);
                    }
                    record(actor, "NAMESPACE_ENTITLEMENT_MAPPING_UPDATED", organizationId, mappingId,
                            mappingUpdateDetail(current, request.namespaceId(), request.namespaceRole()));
                    return mappingView(updated, freshNamespaces.roles(), authority.platformRoles());
                }
                var target = entitlements.findMappingByGroup(organizationId, current.connectionId(),
                        current.externalGroupId(), request.namespaceId());
                if (target.filter(existing -> existing.status()
                        != NamespaceEntitlementMappingStatus.ARCHIVED).isPresent()) {
                    throw new DomainConflictException("error.namespace.entitlement.mapping.duplicate");
                }
                long previousNamespaceRevision = entitlements.namespaceRevision(current.namespaceId());
                Mapping archived = entitlements.changeMappingStatus(
                        organizationId, mappingId, NamespaceEntitlementMappingStatus.ARCHIVED,
                        actor, now);
                for (Grant grant : grants) {
                    entitlements.revokeGrant(mappingId, grant.userId(), now);
                    record(actor, "NAMESPACE_ENTITLEMENT_REVOKED", organizationId, grant.userId(),
                            revocationDetail(grant));
                }
                Run run = entitlements.insertRun(
                        UUID.randomUUID().toString(), organizationId, mappingId, "APPLIED",
                        archived.revision(), "mapping:MOVED", previousNamespaceRevision,
                        encode(changes), summary(changes.size()), null, null, actor, now);
                entitlements.updateRun(
                        organizationId, mappingId, run.id(), "APPLIED",
                        summary(changes.size()), null, now);
                record(actor, "NAMESPACE_ENTITLEMENT_MAPPING_ARCHIVED", organizationId, mappingId,
                        detail(current.connectionId(), current.externalGroupId(), current.namespaceId(),
                                current.namespaceRole()));
                Mapping replacement = target
                        .map(existing -> entitlements.reactivateMapping(
                                organizationId, existing.id(), request.namespaceRole(), actor, now))
                        .orElseGet(() -> entitlements.insertMapping(
                                UUID.randomUUID().toString(), organizationId, current.connectionId(),
                                current.externalGroupId(), request.namespaceId(), request.namespaceRole(),
                                actor, now));
                record(actor, target.isPresent()
                                ? "NAMESPACE_ENTITLEMENT_MAPPING_REACTIVATED"
                                : "NAMESPACE_ENTITLEMENT_MAPPING_CREATED",
                        organizationId, replacement.id(),
                        detail(replacement.connectionId(), replacement.externalGroupId(),
                                replacement.namespaceId(), replacement.namespaceRole()));
                record(actor, "NAMESPACE_ENTITLEMENT_MAPPING_MOVED", organizationId, mappingId,
                        mappingMoveDetail(current, replacement));
                return mappingView(replacement, freshNamespaces.roles(), authority.platformRoles());
            });
        } catch (DataIntegrityViolationException | EmptyResultDataAccessException duplicate) {
            throw new DomainConflictException("error.namespace.entitlement.mapping.duplicate");
        }
    }

    public EntitlementMapping suspend(
            String organizationId, String mappingId, String actor,
            Map<Long, NamespaceRole> actorNamespaceRoles, Set<String> platformRoles
    ) {
        return changeStatus(organizationId, mappingId, actor,
                NamespaceEntitlementMappingStatus.SUSPENDED, actorNamespaceRoles, platformRoles);
    }

    public EntitlementMapping archive(
            String organizationId, String mappingId, String actor,
            Map<Long, NamespaceRole> actorNamespaceRoles, Set<String> platformRoles
    ) {
        requireOrganizationAuthority(
                organizationId, actor, MANAGE_NAMESPACE_ENTITLEMENTS, platformRoles);
        return inTransaction(() -> {
            entityManager.clear();
            FreshAuthority authority = lockFreshAuthority(organizationId, actor);
            Mapping current = lockMapping(organizationId, mappingId);
            if (current.status() == NamespaceEntitlementMappingStatus.ARCHIVED) {
                FreshNamespaces freshNamespaces = lockFreshNamespaces(
                        actor,
                        List.of(new NamespaceRequirement(current.namespaceId(), current.namespaceRole())),
                        authority);
                return mappingView(current, freshNamespaces.roles(), authority.platformRoles());
            }
            List<Grant> grants = entitlements.findActiveGrantsByMapping(mappingId);
            List<NamespaceRequirement> requirements = grants.isEmpty()
                    ? List.of(new NamespaceRequirement(current.namespaceId(), current.namespaceRole()))
                    : grants.stream()
                            .map(grant -> new NamespaceRequirement(grant.namespaceId(), grant.namespaceRole()))
                            .toList();
            FreshNamespaces freshNamespaces = lockFreshNamespaces(actor, requirements, authority);
            List<EntitlementChange> changes = removals(current, grants);
            long namespaceRevision = entitlements.namespaceRevision(current.namespaceId());
            Instant now = clock.instant();
            Mapping archived = entitlements.changeMappingStatus(
                    organizationId, mappingId, NamespaceEntitlementMappingStatus.ARCHIVED, actor, now);
            for (Grant grant : grants) {
                entitlements.revokeGrant(mappingId, grant.userId(), now);
            }
            Run run = entitlements.insertRun(
                    UUID.randomUUID().toString(), organizationId, mappingId, "APPLIED",
                    archived.revision(), "mapping:ARCHIVED", namespaceRevision,
                    encode(changes), summary(changes.size()), null, null, actor, now);
            entitlements.updateRun(
                    organizationId, mappingId, run.id(), "APPLIED",
                    summary(changes.size()), null, now);
            record(actor, "NAMESPACE_ENTITLEMENT_MAPPING_ARCHIVED", organizationId, mappingId,
                    detail(current.connectionId(), current.externalGroupId(), current.namespaceId(),
                            current.namespaceRole()));
            for (Grant grant : grants) {
                record(actor, "NAMESPACE_ENTITLEMENT_REVOKED", organizationId, grant.userId(), revocationDetail(grant));
            }
            entityManager.flush();
            return mappingView(archived, freshNamespaces.roles(), authority.platformRoles());
        });
    }

    public EntitlementMapping resume(
            String organizationId, String mappingId, String actor,
            Map<Long, NamespaceRole> actorNamespaceRoles, Set<String> platformRoles
    ) {
        requireOrganizationAuthority(
                organizationId, actor, MANAGE_NAMESPACE_ENTITLEMENTS, platformRoles);
        return inTransaction(() -> {
            entityManager.clear();
            FreshAuthority authority = lockFreshAuthority(organizationId, actor);
            Mapping current = lockMapping(organizationId, mappingId);
            if (current.status() == NamespaceEntitlementMappingStatus.ACTIVE) {
                FreshNamespaces freshNamespaces = lockFreshNamespaces(
                        actor,
                        List.of(new NamespaceRequirement(current.namespaceId(), current.namespaceRole())),
                        authority);
                return mappingView(current, freshNamespaces.roles(), authority.platformRoles());
            }
            if (current.status() == NamespaceEntitlementMappingStatus.ARCHIVED) {
                throw new DomainConflictException("error.namespace.entitlement.mapping.inactive");
            }
            requireActiveConnection(organizationId, current.connectionId());
            FreshNamespaces freshNamespaces = lockFreshNamespaces(
                    actor,
                    List.of(new NamespaceRequirement(current.namespaceId(), current.namespaceRole())),
                    authority);
            Mapping updated = entitlements.changeMappingStatus(
                    organizationId, mappingId, NamespaceEntitlementMappingStatus.ACTIVE,
                    actor, clock.instant());
            record(actor, "NAMESPACE_ENTITLEMENT_MAPPING_RESUMED", organizationId, mappingId,
                    detail(current.connectionId(), current.externalGroupId(), current.namespaceId(),
                            current.namespaceRole()));
            return mappingView(updated, freshNamespaces.roles(), authority.platformRoles());
        });
    }

    public EntitlementRun preview(
            String organizationId,
            String mappingId,
            String actor,
            Map<Long, NamespaceRole> actorNamespaceRoles,
            Set<String> platformRoles
    ) {
        requireOrganizationAuthority(
                organizationId, actor, MANAGE_NAMESPACE_ENTITLEMENTS, platformRoles);
        return inTransaction(() -> {
            entityManager.clear();
            FreshAuthority authority = lockFreshAuthority(organizationId, actor);
            Mapping mapping = lockMapping(organizationId, mappingId);
            requireActiveMapping(mapping);
            lockFreshNamespaces(
                    actor,
                    List.of(new NamespaceRequirement(mapping.namespaceId(), mapping.namespaceRole())),
                    authority);
            Snapshot snapshot = snapshot(mapping);
            List<EntitlementChange> changes = diff(mapping, snapshot);
            String status = changes.isEmpty() ? "NO_CHANGES" : "PREVIEWED";
            Instant now = clock.instant();
            Run run = entitlements.insertRun(
                    UUID.randomUUID().toString(), organizationId, mappingId, status,
                    mapping.revision(), snapshot.sourceRevision(), snapshot.namespaceRevision(),
                    encode(changes), summary(changes.size()), null,
                    changes.isEmpty() ? null : now.plus(PREVIEW_LIFETIME), actor, now);
            record(actor, "NAMESPACE_ENTITLEMENT_" + status, organizationId, run.id(),
                    runDetail(mapping, changes.size()));
            return runView(run);
        });
    }

    public EntitlementRun apply(
            String organizationId,
            String mappingId,
            String runId,
            String actor,
            Map<Long, NamespaceRole> actorNamespaceRoles,
            Set<String> platformRoles
    ) {
        requireOrganizationAuthority(
                organizationId, actor, MANAGE_NAMESPACE_ENTITLEMENTS, platformRoles);
        try {
            return inTransaction(() -> {
                entityManager.clear();
                FreshAuthority authority = lockFreshAuthority(organizationId, actor);
                return applyLocked(organizationId, mappingId, runId, actor, authority);
            });
        } catch (ReplayRejectedException replay) {
            recordConflict(
                    organizationId, mappingId, runId, actor,
                    replay.original().messageCode(), true);
            throw replay.original();
        } catch (StaleRunException stale) {
            recordConflict(organizationId, mappingId, runId, actor, stale.getMessageKey());
            throw new DomainConflictException(stale.getMessageKey());
        } catch (DomainConflictException conflict) {
            recordConflict(organizationId, mappingId, runId, actor, conflict.messageCode(), true);
            throw conflict;
        } catch (DomainBadRequestException invalidState) {
            recordConflict(organizationId, mappingId, runId, actor, invalidState.messageCode(), true);
            throw invalidState;
        } catch (DomainNotFoundException missingState) {
            recordConflict(organizationId, mappingId, runId, actor, missingState.messageCode(), true);
            throw missingState;
        }
    }

    public List<EntitlementRun> history(
            String organizationId,
            String mappingId,
            String actor,
            Set<String> platformRoles
    ) {
        requireOrganizationAuthority(
                organizationId, actor, VIEW_DIRECTORY_CONNECTIONS, platformRoles);
        if (entitlements.findMapping(organizationId, mappingId).isEmpty()) {
            throw new DomainNotFoundException("error.namespace.entitlement.mapping.not-found");
        }
        return entitlements.listRuns(organizationId, mappingId).stream().map(this::runView).toList();
    }

    public boolean canProjectFrom(String organizationId, String connectionId) {
        return connections.findByOrganizationIdAndId(organizationId, connectionId)
                .filter(connection -> connection.getStatus() == DirectoryConnectionStatus.ACTIVE)
                .filter(this::supportsGroupProjection)
                .isPresent();
    }

    public record EmployeePreview(ChangeAction pendingAction, boolean stale) {}

    /** Evaluates an already-authorized employee's preview without locking or changing the mapping. */
    public EmployeePreview employeePreview(String organizationId, String mappingId, String runId,
                                           String userId, String membershipId) {
        Mapping mapping = entitlements.findMapping(organizationId, mappingId).orElse(null);
        Run run = entitlements.findRun(organizationId, mappingId, runId).orElse(null);
        if (mapping == null || run == null || !"PREVIEWED".equals(run.status())) {
            return new EmployeePreview(null, true);
        }
        List<EntitlementChange> changes;
        try {
            requireActiveMapping(mapping);
            DirectoryConnection connection = requireActiveConnection(organizationId, mapping.connectionId());
            changes = requireCurrentPreview(mapping, run, () -> snapshot(mapping, connection, false)).changes();
        } catch (StaleRunException | DomainConflictException | DomainNotFoundException rejected) {
            return new EmployeePreview(null, true);
        }
        return new EmployeePreview(changes.stream()
                .filter(change -> (userId != null && userId.equals(change.userId()))
                        || (membershipId != null && membershipId.equals(change.membershipId())))
                .map(EntitlementChange::action)
                .findFirst().orElse(null), false);
    }

    @EventListener
    public void lockApprovalSource(DirectoryMembershipBindingEvent event) {
        entitlements.lockApprovalSource(event.organizationId(), event.membershipId());
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void materializeApprovedMembership(DirectoryMembershipBindingEvent event) {
        entityManager.flush();
        for (BoundApproval approval : entitlements.findClaimableApprovals(
                event.organizationId(), event.membershipId(), event.userId())) {
            if (!canProjectFrom(event.organizationId(), approval.connectionId())) {
                continue;
            }
            entitlements.upsertGrant(UUID.randomUUID().toString(), event.organizationId(), approval.mappingId(),
                    approval.connectionId(), approval.externalGroupId(), approval.namespaceId(), event.userId(),
                    approval.role(), clock.instant());
            entitlements.removeApproval(approval.mappingId(), event.membershipId());
            record(event.userId(), "NAMESPACE_ENTITLEMENT_MATERIALIZED", event.organizationId(), event.membershipId(),
                    AuditDetail.builder().put("mappingId", approval.mappingId()).put("runId", approval.runId())
                            .put("namespaceId", approval.namespaceId()).put("namespaceRole", approval.role().name())
                            .put("approvedBy", approval.approvedBy()).put("userId", event.userId()).build());
        }
    }

    private EntitlementRun applyLocked(
            String organizationId,
            String mappingId,
            String runId,
            String actor,
            FreshAuthority authority
    ) {
        Mapping mapping = lockMapping(organizationId, mappingId);
        Run run = entitlements.findRun(organizationId, mappingId, runId)
                .orElseThrow(() -> new DomainNotFoundException("error.namespace.entitlement.run.not-found"));
        boolean completedReplay = "APPLIED".equals(run.status()) || "NO_CHANGES".equals(run.status());
        FreshNamespaces freshNamespaces;
        try {
            freshNamespaces = lockFreshNamespaces(
                    actor,
                    List.of(new NamespaceRequirement(mapping.namespaceId(), mapping.namespaceRole())),
                    authority);
        } catch (DomainForbiddenException
                | DomainConflictException
                | DomainBadRequestException
                | DomainNotFoundException rejected) {
            if (completedReplay) {
                throw new ReplayRejectedException(rejected);
            }
            throw rejected;
        }
        Namespace namespace = freshNamespaces.namespace(mapping.namespaceId());
        if (completedReplay) {
            try {
                requireActiveMapping(mapping);
                requireActiveNamespace(namespace);
                requireNamespaceAuthority(actor, namespace, mapping.namespaceRole(),
                        freshNamespaces.roles(), authority.platformRoles());
                requireActiveConnection(organizationId, mapping.connectionId());
                return runView(run);
            } catch (DomainConflictException
                    | DomainBadRequestException
                    | DomainForbiddenException
                    | DomainNotFoundException rejected) {
                throw new ReplayRejectedException(rejected);
            }
        }
        requireActiveMapping(mapping);
        requireActiveNamespace(namespace);
        requireNamespaceAuthority(actor, namespace, mapping.namespaceRole(),
                freshNamespaces.roles(), authority.platformRoles());
        requireActiveConnection(organizationId, mapping.connectionId());
        if (!"PREVIEWED".equals(run.status())) {
            throw new DomainConflictException("error.namespace.entitlement.run.not-applicable");
        }
        CurrentPreview current = requireCurrentPreview(mapping, run, () -> snapshot(mapping));
        List<EntitlementChange> expected = current.changes();
        for (EntitlementChange change : expected) {
            if (change.membershipId() != null) {
                if (change.action() == ChangeAction.REMOVE) {
                    entitlements.removeApproval(mappingId, change.membershipId());
                } else {
                    Snapshot snapshot = current.snapshot();
                    OrganizationMembership member = snapshot.pending().get(change.membershipId());
                    Approval approval = new Approval(member.getId(), member.getAuthorityVersion(), snapshot.connectionVersion());
                    if (!entitlements.approveMembership(mapping, snapshot.groupId(), approval, runId, actor)) {
                        throw new StaleRunException("error.namespace.entitlement.stale");
                    }
                }
            } else if (change.action() == ChangeAction.REMOVE) {
                entitlements.revokeGrant(mappingId, change.userId(), clock.instant());
                record(actor, "NAMESPACE_ENTITLEMENT_REVOKED", organizationId, change.userId(),
                        revocationDetail(
                                mapping.id(), change.userId(),
                                change.namespaceId(), change.namespaceRole()));
            } else {
                entitlements.upsertGrant(
                        UUID.randomUUID().toString(), organizationId, mappingId, mapping.connectionId(),
                        mapping.externalGroupId(), mapping.namespaceId(), change.userId(),
                        mapping.namespaceRole(), clock.instant());
            }
        }
        entitlements.updateRun(
                organizationId, mappingId, runId, "APPLIED",
                summary(expected.size()), null, clock.instant());
        record(actor, "NAMESPACE_ENTITLEMENT_APPLIED", organizationId, runId, runDetail(mapping, expected.size()));
        entityManager.flush();
        return runView(entitlements.findRun(organizationId, mappingId, runId).orElseThrow());
    }

    private CurrentPreview requireCurrentPreview(Mapping mapping, Run run, Supplier<Snapshot> source) {
        if (run.expiresAt() == null || !clock.instant().isBefore(run.expiresAt())) {
            throw new StaleRunException("error.namespace.entitlement.run.expired");
        }
        if (mapping.revision() != run.mappingRevision()) {
            throw new StaleRunException("error.namespace.entitlement.stale");
        }
        Snapshot snapshot = source.get();
        if (!snapshot.sourceRevision().equals(run.sourceRevision())
                || snapshot.namespaceRevision() != run.namespaceRevision()) {
            throw new StaleRunException("error.namespace.entitlement.stale");
        }
        List<EntitlementChange> expected = diff(mapping, snapshot);
        if (!expected.equals(decodeChanges(run.changes()))) {
            throw new StaleRunException("error.namespace.entitlement.stale");
        }
        return new CurrentPreview(snapshot, expected);
    }

    private void recordConflict(
            String organizationId, String mappingId, String runId,
            String actor, String errorCode
    ) {
        recordConflict(organizationId, mappingId, runId, actor, errorCode, false);
    }

    private void recordConflict(
            String organizationId, String mappingId, String runId,
            String actor, String errorCode, boolean allowCompletedRun
    ) {
        inTransaction(() -> {
            Run original = entitlements.findRun(organizationId, mappingId, runId).orElse(null);
            if (original == null || (!allowCompletedRun
                    && ("APPLIED".equals(original.status())
                    || "NO_CHANGES".equals(original.status())))) {
                return null;
            }
            insertConflictRun(organizationId, mappingId, runId, actor, errorCode, original);
            return null;
        });
    }

    private void insertConflictRun(
            String organizationId, String mappingId, String runId,
            String actor, String errorCode, Run original
    ) {
        Run conflict = entitlements.insertRun(
                UUID.randomUUID().toString(), organizationId, mappingId, "CONFLICT",
                original.mappingRevision(), original.sourceRevision(), original.namespaceRevision(),
                original.changes(), original.result(), errorCode, null, actor, clock.instant());
        record(actor, "NAMESPACE_ENTITLEMENT_CONFLICT", organizationId, conflict.id(),
                AuditDetail.builder()
                        .put("sourceRunId", runId)
                        .put("errorCode", errorCode)
                        .build());
    }

    private Snapshot snapshot(Mapping mapping) {
        return snapshot(mapping, lockActiveConnection(mapping.organizationId(), mapping.connectionId()), true);
    }

    private Snapshot snapshot(Mapping mapping, DirectoryConnection connection, boolean lock) {
        DirectoryGroup group = groups.findByExternalId(
                        new Scope(mapping.organizationId(), connection.getId()), mapping.externalGroupId())
                .orElseThrow(() -> new DomainNotFoundException("error.namespace.entitlement.group.not-found"));
        String sourceRevision = "group:" + group.id() + ":" + group.revision()
                + (group.deleted() ? ":deleted" : "");
        if (group.deleted()) {
            return new Snapshot(
                    group.id(), sourceRevision, connection.getAuthorityVersion(),
                    entitlements.namespaceRevision(mapping.namespaceId()), Map.of(), Map.of());
        }
        Scope scope = new Scope(mapping.organizationId(), connection.getId());
        List<String> membershipIds = connection.getProtocol() == DirectoryConnectionProtocol.LDAP
                ? groups.ldapProjectionMembers(scope, group.id(), lock)
                : groups.members(scope, List.of(group.id())).getOrDefault(group.id(), List.of());
        Map<String, OrganizationMembership> membershipsById = membershipIds.isEmpty()
                ? Map.of()
                : memberships.findByOrganizationIdAndIdIn(mapping.organizationId(), membershipIds)
                        .stream()
                        .collect(Collectors.toMap(OrganizationMembership::getId, membership -> membership));
        Map<String, String> desired = new LinkedHashMap<>();
        Map<String, OrganizationMembership> pending = new LinkedHashMap<>();
        for (String membershipId : membershipIds) {
            OrganizationMembership membership = membershipsById.get(membershipId);
            if (membership == null) {
                continue;
            }
            if (membership.getStatus() == OrganizationMembershipStatus.ACTIVE && membership.getUserId() != null) {
                desired.put(membership.getUserId(), displayName(membership));
            } else if ((connection.getProtocol() == DirectoryConnectionProtocol.SCIM_2_0
                    || connection.getProtocol() == DirectoryConnectionProtocol.LDAP)
                    && membership.getStatus() == OrganizationMembershipStatus.PROVISIONED && membership.getUserId() == null
                    && membership.getSourceType() == MembershipSourceType.DIRECTORY && membership.getSourceId() != null
                    && membership.getSourceId().startsWith(connection.getId() + ":")) {
                pending.put(membershipId, membership);
            }
        }
        if (!pending.isEmpty()) {
            sourceRevision += ":pending:" + connection.getAuthorityVersion() + ":" + pendingRevision(pending);
        }
        return new Snapshot(group.id(), sourceRevision, connection.getAuthorityVersion(),
                entitlements.namespaceRevision(mapping.namespaceId()), desired, pending);
    }

    private String pendingRevision(Map<String, OrganizationMembership> pending) {
        // Include lifecycle changes between preview and apply even when the visible ADD looks identical again.
        String versions = pending.values().stream().sorted(Comparator.comparing(OrganizationMembership::getId))
                .map(member -> member.getId() + ":" + member.getAuthorityVersion()).collect(Collectors.joining(","));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(versions.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private List<EntitlementChange> diff(Mapping mapping, Snapshot snapshot) {
        Map<String, Grant> existing = entitlements.findActiveGrantsByMapping(mapping.id()).stream()
                .collect(Collectors.toMap(Grant::userId, grant -> grant));
        List<EntitlementChange> changes = new ArrayList<>();
        for (Map.Entry<String, String> desired : snapshot.desired().entrySet()) {
            Grant grant = existing.remove(desired.getKey());
            if (grant == null) {
                changes.add(change(ChangeAction.ADD, desired.getKey(), desired.getValue(), mapping));
            } else if (!grant.namespaceId().equals(mapping.namespaceId())
                    || grant.namespaceRole() != mapping.namespaceRole()) {
                changes.add(change(ChangeAction.UPDATE, desired.getKey(), desired.getValue(), mapping));
            }
        }
        for (Grant grant : existing.values()) {
            changes.add(change(ChangeAction.REMOVE, grant.userId(), null, mapping));
        }
        Map<String, Approval> approvals = entitlements.findApprovalsByMapping(mapping.id()).stream()
                .collect(Collectors.toMap(Approval::membershipId, approval -> approval));
        for (OrganizationMembership member : snapshot.pending().values()) {
            Approval approval = approvals.remove(member.getId());
            if (approval == null || approval.membershipVersion() != member.getAuthorityVersion()
                    || approval.connectionVersion() != snapshot.connectionVersion()) {
                changes.add(new EntitlementChange(approval == null ? ChangeAction.ADD : ChangeAction.UPDATE,
                        null, member.getId(), displayName(member), mapping.namespaceId(), mapping.namespaceRole()));
            }
        }
        for (String membershipId : approvals.keySet()) {
            changes.add(new EntitlementChange(ChangeAction.REMOVE, null, membershipId, null,
                    mapping.namespaceId(), mapping.namespaceRole()));
        }
        changes.sort(CHANGE_ORDER);
        return List.copyOf(changes);
    }

    private EntitlementChange change(
            ChangeAction action, String userId, String displayName, Mapping mapping
    ) {
        return new EntitlementChange(action, userId, null, displayName,
                mapping.namespaceId(), mapping.namespaceRole());
    }

    private List<EntitlementChange> removals(Mapping mapping, List<Grant> grants) {
        List<EntitlementChange> changes = new ArrayList<>();
        for (Grant grant : grants) {
            changes.add(change(ChangeAction.REMOVE, grant.userId(), null, grant));
        }
        for (Approval approval : entitlements.findApprovalsByMapping(mapping.id())) {
            changes.add(new EntitlementChange(ChangeAction.REMOVE, null, approval.membershipId(), null,
                    mapping.namespaceId(), mapping.namespaceRole()));
        }
        changes.sort(CHANGE_ORDER);
        return changes;
    }

    private EntitlementChange change(
            ChangeAction action, String userId, String displayName, Grant grant
    ) {
        return new EntitlementChange(action, userId, null, displayName,
                grant.namespaceId(), grant.namespaceRole());
    }

    private EntitlementMapping changeStatus(
            String organizationId, String mappingId, String actor,
            NamespaceEntitlementMappingStatus status,
            Map<Long, NamespaceRole> actorNamespaceRoles, Set<String> platformRoles
    ) {
        requireOrganizationAuthority(
                organizationId, actor, MANAGE_NAMESPACE_ENTITLEMENTS, platformRoles);
        return inTransaction(() -> {
            entityManager.clear();
            FreshAuthority authority = lockFreshAuthority(organizationId, actor);
            Mapping current = lockMapping(organizationId, mappingId);
            requireActiveMapping(current);
            FreshNamespaces freshNamespaces = lockFreshNamespaces(
                    actor,
                    List.of(new NamespaceRequirement(current.namespaceId(), current.namespaceRole())),
                    authority);
            Mapping updated = entitlements.changeMappingStatus(
                    organizationId, mappingId, status, actor, clock.instant());
            record(actor, "NAMESPACE_ENTITLEMENT_MAPPING_" + status.name(),
                    organizationId, mappingId,
                    detail(current.connectionId(), current.externalGroupId(), current.namespaceId(),
                            current.namespaceRole()));
            return mappingView(updated, freshNamespaces.roles(), authority.platformRoles());
        });
    }

    private EntitlementMapping mappingView(
            Mapping mapping,
            Map<Long, NamespaceRole> actorNamespaceRoles,
            Set<String> platformRoles
    ) {
        DirectoryConnection connection = connections
                .findByOrganizationIdAndId(mapping.organizationId(), mapping.connectionId()).orElse(null);
        DirectoryGroup group = connection == null ? null
                : groups.findByExternalId(
                        new Scope(mapping.organizationId(), mapping.connectionId()), mapping.externalGroupId())
                .orElse(null);
        Namespace namespace = namespaces.findById(mapping.namespaceId()).orElse(null);
        return new EntitlementMapping(
                mapping.id(),
                mapping.connectionId(),
                connection == null ? null : connection.getProtocol().name(),
                mapping.externalGroupId(),
                group == null ? null : group.displayName(),
                mapping.namespaceId(),
                namespace == null ? null : namespace.getSlug(),
                namespace == null ? null : namespace.getDisplayName(),
                mapping.namespaceRole(),
                mapping.status(),
                mapping.revision(),
                mapping.status() != NamespaceEntitlementMappingStatus.ACTIVE
                        || connection == null
                        || connection.getStatus() != DirectoryConnectionStatus.ACTIVE
                        || !supportsGroupProjection(connection)
                        || namespace == null
                        || namespace.getStatus() != NamespaceStatus.ACTIVE
                        ? null
                        : entitlements.latestRunStatus(
                                mapping.organizationId(), mapping.id(), mapping.revision()),
                canManageMapping(mapping, actorNamespaceRoles, platformRoles),
                mapping.createdAt(),
                mapping.updatedAt());
    }

    private boolean canManageMapping(
            Mapping mapping,
            Map<Long, NamespaceRole> actorNamespaceRoles,
            Set<String> platformRoles
    ) {
        NamespaceRole actorRole = actorNamespaceRoles == null
                ? null
                : actorNamespaceRoles.get(mapping.namespaceId());
        return canManageTargetRole(mapping.namespaceRole(), actorRole, isSuperAdmin(platformRoles));
    }

    public boolean canManageTargetRole(NamespaceRole requestedRole, NamespaceRole actorRole, boolean superAdmin) {
        return superAdmin || (isNamespaceAdmin(actorRole)
                && (requestedRole != NamespaceRole.OWNER || actorRole == NamespaceRole.OWNER));
    }

    private CandidateConnections candidateConnections(String organizationId) {
        List<EntitlementConnection> result = new ArrayList<>();
        boolean truncated = false;
        int remaining = CANDIDATE_LIMIT;
        for (DirectoryConnection connection : connections.findByOrganizationId(organizationId)) {
            if (connection.getStatus() != DirectoryConnectionStatus.ACTIVE
                    || !supportsGroupProjection(connection)) {
                continue;
            }
            Scope scope = new Scope(organizationId, connection.getId());
            if (remaining == 0) {
                var probe = groups.list(scope, new Filter(null, null), 0, 1);
                if (probe.total() > 0) {
                    truncated = true;
                    break;
                }
                continue;
            }
            int offset = 0;
            boolean exhausted = false;
            List<DirectoryGroup> visibleGroups = new ArrayList<>();
            while (remaining > 0) {
                int count = Math.min(CANDIDATE_LIMIT, remaining);
                var page = groups.list(scope, new Filter(null, null), offset, count);
                List<DirectoryGroup> eligible = page.groups().stream()
                        .filter(group -> !group.deleted())
                        .filter(group -> group.externalId() != null && !group.externalId().isBlank())
                        .limit(remaining)
                        .toList();
                visibleGroups.addAll(eligible);
                remaining -= eligible.size();
                offset += page.groups().size();
                exhausted = offset >= page.total() || page.groups().isEmpty();
                if (exhausted) {
                    break;
                }
            }
            if (!visibleGroups.isEmpty()) {
                Map<String, List<String>> members = groups.members(scope,
                        visibleGroups.stream().map(DirectoryGroup::id).toList());
                List<EntitlementGroup> candidates = visibleGroups.stream()
                        .map(group -> new EntitlementGroup(
                                group.externalId(),
                                group.displayName(),
                                members.getOrDefault(group.id(), List.of()).size()))
                        .toList();
                result.add(new EntitlementConnection(
                        connection.getId(), connection.getProtocol().name(), candidates));
            }
            if (!exhausted) {
                truncated = true;
                break;
            }
        }
        return new CandidateConnections(List.copyOf(result), truncated);
    }

    private CandidateNamespaces candidateNamespaces(
            Map<Long, NamespaceRole> actorNamespaceRoles, Set<String> platformRoles
    ) {
        boolean superAdmin = isSuperAdmin(platformRoles);
        Map<Long, NamespaceRole> roles = actorNamespaceRoles == null ? Map.of() : actorNamespaceRoles;
        if (superAdmin) {
            List<Namespace> candidates = new ArrayList<>();
            boolean hasMore;
            int pageIndex = 0;
            do {
                var page = namespaces.findByStatus(
                        NamespaceStatus.ACTIVE, PageRequest.of(pageIndex++, CANDIDATE_LIMIT));
                candidates.addAll(page.getContent());
                hasMore = page.hasNext();
            } while (hasMore && namespaceCandidates(candidates, roles, true).size() <= CANDIDATE_LIMIT);
            List<EntitlementNamespace> visible = namespaceCandidates(candidates, roles, true);
            return new CandidateNamespaces(
                    visible.stream().limit(CANDIDATE_LIMIT).toList(),
                    visible.size() > CANDIDATE_LIMIT || hasMore);
        }
        List<Namespace> candidates = namespaces.findByIdIn(roles.entrySet().stream()
                .filter(entry -> isNamespaceAdmin(entry.getValue()))
                .map(Map.Entry::getKey)
                .toList());
        List<EntitlementNamespace> visible = namespaceCandidates(candidates, roles, false);
        return new CandidateNamespaces(
                visible.stream().limit(CANDIDATE_LIMIT).toList(),
                visible.size() > CANDIDATE_LIMIT);
    }

    private List<EntitlementNamespace> namespaceCandidates(
            List<Namespace> candidates,
            Map<Long, NamespaceRole> roles,
            boolean superAdmin
    ) {
        return candidates
                .stream()
                .filter(namespace -> namespace.getType() == NamespaceType.TEAM)
                .filter(namespace -> namespace.getStatus() == NamespaceStatus.ACTIVE)
                .map(namespace -> new EntitlementNamespace(
                        namespace.getId(), namespace.getSlug(), namespace.getDisplayName(),
                        superAdmin || roles.get(namespace.getId()) == NamespaceRole.OWNER))
                .sorted(Comparator.comparing(EntitlementNamespace::slug))
                .toList();
    }

    private FreshAuthority lockFreshAuthority(String organizationId, String actor) {
        users.findLockedFreshById(actor)
                .orElseThrow(() -> new DomainForbiddenException(
                        "error.organization.permission.denied"));
        Organization organization = organizations.findByIdForWrite(organizationId)
                .orElseThrow(() -> new DomainNotFoundException("error.organization.not-found"));
        entityManager.refresh(organization);
        if (organization.getStatus() != OrganizationStatus.ACTIVE) {
            throw new DomainConflictException("error.organization.inactive");
        }
        Set<String> freshPlatformRoles = Set.copyOf(rbac.getUserRoleCodes(actor));
        requireOrganizationAuthority(
                organizationId, actor, MANAGE_NAMESPACE_ENTITLEMENTS, freshPlatformRoles);
        return new FreshAuthority(freshPlatformRoles);
    }

    private FreshNamespaces lockFreshNamespaces(
            String actor,
            Collection<NamespaceRequirement> requestedAuthorities,
            FreshAuthority authority
    ) {
        Map<Long, NamespaceRole> requested = new LinkedHashMap<>();
        for (NamespaceRequirement requirement : requestedAuthorities) {
            if (requirement.namespaceId() == null || requirement.requiredRole() == null) {
                throw new DomainBadRequestException(
                        "error.namespace.entitlement.namespace.unsupported");
            }
            requested.merge(
                    requirement.namespaceId(),
                    requirement.requiredRole(),
                    (left, right) -> left.ordinal() <= right.ordinal() ? left : right);
        }

        Map<Long, Namespace> locked = new LinkedHashMap<>();
        Map<Long, NamespaceRole> effective = new LinkedHashMap<>();
        for (Long namespaceId : requested.keySet().stream().sorted().toList()) {
            Namespace namespace = namespaces.findLockedById(namespaceId)
                    .orElseThrow(() -> new DomainNotFoundException(
                            "error.namespace.entitlement.namespace.not-found"));
            entityManager.refresh(namespace);
            requireActiveNamespace(namespace);
            locked.put(namespaceId, namespace);
            namespaceAccess.findRole(namespaceId, actor).ifPresent(role -> effective.put(namespaceId, role));
        }
        for (Map.Entry<Long, NamespaceRole> requirement : requested.entrySet()) {
            NamespaceRole actorRole = effective.get(requirement.getKey());
            Map<Long, NamespaceRole> currentRole = actorRole == null
                    ? Map.of()
                    : Map.of(requirement.getKey(), actorRole);
            requireNamespaceAuthority(
                    actor,
                    locked.get(requirement.getKey()),
                    requirement.getValue(),
                    currentRole,
                    authority.platformRoles());
        }
        return new FreshNamespaces(Map.copyOf(locked), Map.copyOf(effective));
    }

    private void requireNamespaceAuthority(
            String actor,
            Namespace namespace,
            NamespaceRole requestedRole,
            Map<Long, NamespaceRole> actorNamespaceRoles,
            Set<String> platformRoles
    ) {
        boolean superAdmin = isSuperAdmin(platformRoles);
        NamespaceRole actorRole = actorNamespaceRoles == null ? null : actorNamespaceRoles.get(namespace.getId());
        if (!superAdmin && !isNamespaceAdmin(actorRole)) {
            throw new DomainForbiddenException("error.namespace.entitlement.namespace.permission");
        }
        if (requestedRole == NamespaceRole.OWNER && !superAdmin && actorRole != NamespaceRole.OWNER) {
            throw new DomainForbiddenException("error.namespace.entitlement.namespace.permission");
        }
    }

    private record FreshAuthority(Set<String> platformRoles) {}

    private record FreshNamespaces(
            Map<Long, Namespace> namespaces,
            Map<Long, NamespaceRole> roles
    ) {
        private Namespace namespace(Long namespaceId) {
            Namespace namespace = namespaces.get(namespaceId);
            if (namespace == null) {
                throw new DomainNotFoundException(
                        "error.namespace.entitlement.namespace.not-found");
            }
            return namespace;
        }
    }

    private record NamespaceRequirement(Long namespaceId, NamespaceRole requiredRole) {}

    private boolean isNamespaceAdmin(NamespaceRole role) {
        return role == NamespaceRole.OWNER || role == NamespaceRole.ADMIN;
    }

    private Set<OrganizationRole> requireOrganizationAuthority(
            String organizationId,
            String actor,
            OrganizationAdministrativeAction action,
            Set<String> platformRoles
    ) {
        if (isSuperAdmin(platformRoles)) {
            return Set.of();
        }
        return authorization.requireAllowed(organizationId, actor, action);
    }

    private boolean isSuperAdmin(Set<String> platformRoles) {
        return platformRoles != null && platformRoles.contains("SUPER_ADMIN");
    }

    private boolean supportsGroupProjection(DirectoryConnection connection) {
        return switch (connection.getProtocol()) {
            case LDAP -> ldapSync.getObject().groupsEnabled(connection.getOrganizationId(), connection.getId())
                    || pullProjectionAllowed(connection);
            case SCIM_2_0 -> directorySettings.isGroupsEnabled()
                    && directorySettings.allows(connection.getOrganizationId());
            case FEISHU -> feishuSettings.allows(connection.getOrganizationId())
                    && reconciliationSources.find(new Scope(
                            connection.getOrganizationId(), connection.getId()))
                    .map(source -> source.appId().equals(feishuSettings.getAppId()))
                    .orElse(false);
            case AD, DINGTALK, WECOM -> pullProjectionAllowed(connection);
        };
    }

    private boolean pullProjectionAllowed(DirectoryConnection connection) {
        return reconciliationSources.find(new Scope(connection.getOrganizationId(), connection.getId()))
                .map(source -> pullSettings.allows(connection.getOrganizationId(), connection.getProtocol(), source))
                .orElse(false);
    }

    private void requireGroupProjectionCapability(DirectoryConnection connection) {
        if (!supportsGroupProjection(connection)) {
            throw new DomainConflictException(
                    "error.namespace.entitlement.source.unsupported");
        }
    }

    private DirectoryConnection requireActiveConnection(String organizationId, String connectionId) {
        DirectoryConnection connection = connections.findByOrganizationIdAndId(organizationId, connectionId)
                .orElseThrow(() -> new DomainNotFoundException("error.directory.connection.not-found"));
        if (connection.getStatus() != DirectoryConnectionStatus.ACTIVE) {
            throw new DomainConflictException("error.directory.reconciliation.inactive-source");
        }
        requireGroupProjectionCapability(connection);
        return connection;
    }

    private DirectoryConnection lockActiveConnection(String organizationId, String connectionId) {
        DirectoryConnection connection = connections
                .findByOrganizationIdAndIdForUpdate(organizationId, connectionId)
                .orElseThrow(() -> new DomainNotFoundException("error.directory.connection.not-found"));
        if (connection.getStatus() != DirectoryConnectionStatus.ACTIVE) {
            throw new DomainConflictException("error.directory.reconciliation.inactive-source");
        }
        requireGroupProjectionCapability(connection);
        return connection;
    }

    private DirectoryGroup requireGroup(DirectoryConnection connection, String externalGroupId) {
        if (externalGroupId == null || externalGroupId.isBlank()) {
            throw new DomainBadRequestException("error.namespace.entitlement.group.invalid");
        }
        return groups.findByExternalId(new Scope(connection.getOrganizationId(), connection.getId()), externalGroupId)
                .filter(group -> !group.deleted())
                .orElseThrow(() -> new DomainNotFoundException("error.namespace.entitlement.group.not-found"));
    }

    private void requireActiveNamespace(Namespace namespace) {
        if (namespace.getStatus() != NamespaceStatus.ACTIVE) {
            throw new DomainBadRequestException("error.namespace.entitlement.namespace.unsupported");
        }
        if (namespace.getType() != NamespaceType.TEAM) {
            throw new DomainBadRequestException("error.namespace.entitlement.namespace.unsupported");
        }
    }

    private Mapping lockMapping(String organizationId, String mappingId) {
        return entitlements.findMappingForUpdate(organizationId, mappingId)
                .orElseThrow(() -> new DomainNotFoundException("error.namespace.entitlement.mapping.not-found"));
    }

    private void requireActiveMapping(Mapping mapping) {
        if (mapping.status() == NamespaceEntitlementMappingStatus.ACTIVE) {
            return;
        }
        if (mapping.status() == NamespaceEntitlementMappingStatus.SUSPENDED) {
            throw new DomainConflictException("error.namespace.entitlement.mapping.suspended");
        }
        throw new DomainConflictException("error.namespace.entitlement.mapping.inactive");
    }

    private String displayName(OrganizationMembership membership) {
        if (membership.getDisplayName() != null && !membership.getDisplayName().isBlank()) {
            return membership.getDisplayName();
        }
        if (membership.getSourceUserName() != null && !membership.getSourceUserName().isBlank()) {
            return membership.getSourceUserName();
        }
        return membership.getUserId();
    }

    private EntitlementRun runView(Run run) {
        return new EntitlementRun(
                run.id(), run.mappingId(), run.status(), run.mappingRevision(), run.sourceRevision(),
                run.namespaceRevision(), decodeChanges(run.changes()), run.errorCode(),
                run.expiresAt(), run.createdAt(), run.appliedAt());
    }

    private void record(String actor, String action, String organizationId, String target, String detail) {
        audit.recordOrganizationAdministration(
                actor, action, organizationId, target, requestIds.current(), detail);
    }

    private String detail(String connectionId, String externalGroupId, Long namespaceId, NamespaceRole role) {
        return AuditDetail.builder()
                .put("connectionId", connectionId)
                .put("externalGroupId", externalGroupId)
                .put("namespaceId", namespaceId)
                .put("namespaceRole", role.name())
                .build();
    }

    private String mappingUpdateDetail(Mapping current, Long namespaceId, NamespaceRole role) {
        return AuditDetail.builder()
                .put("connectionId", current.connectionId())
                .put("externalGroupId", current.externalGroupId())
                .put("previousNamespaceId", current.namespaceId())
                .put("previousNamespaceRole", current.namespaceRole().name())
                .put("namespaceId", namespaceId)
                .put("namespaceRole", role.name())
                .build();
    }

    private String mappingMoveDetail(Mapping current, Mapping replacement) {
        return AuditDetail.builder()
                .put("connectionId", current.connectionId())
                .put("externalGroupId", current.externalGroupId())
                .put("previousMappingId", current.id())
                .put("previousNamespaceId", current.namespaceId())
                .put("previousNamespaceRole", current.namespaceRole().name())
                .put("mappingId", replacement.id())
                .put("namespaceId", replacement.namespaceId())
                .put("namespaceRole", replacement.namespaceRole().name())
                .build();
    }

    private String runDetail(Mapping mapping, int changeCount) {
        return AuditDetail.builder()
                .put("mappingId", mapping.id())
                .put("changeCount", changeCount)
                .put("namespaceId", mapping.namespaceId())
                .build();
    }

    private String revocationDetail(Grant grant) {
        return revocationDetail(
                grant.mappingId(), grant.userId(), grant.namespaceId(), grant.namespaceRole());
    }

    private String revocationDetail(
            String mappingId, String userId, Long namespaceId, NamespaceRole role
    ) {
        return AuditDetail.builder()
                .put("mappingId", mappingId)
                .put("namespaceId", namespaceId)
                .put("namespaceRole", role.name())
                .put("userId", userId)
                .build();
    }

    private String summary(int changeCount) {
        return AuditDetail.of("changeCount", changeCount);
    }

    private String encode(List<EntitlementChange> changes) {
        try {
            return mapper.writeValueAsString(changes);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Cannot serialize Namespace entitlement changes");
        }
    }

    private List<EntitlementChange> decodeChanges(String value) {
        try {
            return mapper.readValue(value, CHANGES);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Cannot read Namespace entitlement changes");
        }
    }

    private <T> T inTransaction(java.util.function.Supplier<T> action) {
        return new TransactionTemplate(transactionManager).execute(status -> action.get());
    }

    private record Snapshot(
            String groupId,
            String sourceRevision,
            long connectionVersion,
            long namespaceRevision,
            Map<String, String> desired,
            Map<String, OrganizationMembership> pending
    ) {}

    private record CurrentPreview(Snapshot snapshot, List<EntitlementChange> changes) {}

    private static final Comparator<EntitlementChange> CHANGE_ORDER = Comparator.comparing(EntitlementChange::action)
            .thenComparing(EntitlementChange::userId, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(EntitlementChange::membershipId, Comparator.nullsLast(Comparator.naturalOrder()));

    private record CandidateConnections(
            List<EntitlementConnection> connections,
            boolean truncated
    ) {}

    private record CandidateNamespaces(
            List<EntitlementNamespace> namespaces,
            boolean truncated
    ) {}

    private static final class StaleRunException extends RuntimeException {
        private final String messageKey;

        private StaleRunException(String messageKey) {
            super(messageKey);
            this.messageKey = messageKey;
        }

        private String getMessageKey() {
            return messageKey;
        }
    }

    private static final class ReplayRejectedException extends LocalizedDomainException {
        private final LocalizedDomainException original;

        private ReplayRejectedException(LocalizedDomainException original) {
            super(original.messageCode(), original.messageArgs());
            this.original = original;
        }

        private LocalizedDomainException original() {
            return original;
        }

        @Override
        public int statusCode() {
            return original.statusCode();
        }
    }
}
