package com.iflytek.skillhub.service.organization;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_NAMESPACE_ENTITLEMENTS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_DIRECTORY_CONNECTIONS;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.config.DirectoryProvisioningProperties;
import com.iflytek.skillhub.config.FeishuDirectoryProperties;
import com.iflytek.skillhub.domain.audit.AuditDetail;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.namespace.Namespace;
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
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementMappingStatus;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementRepository;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementRepository.Grant;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementRepository.Mapping;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementRepository.Run;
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
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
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

    private final OrganizationAuthorizationService authorization;
    private final OrganizationAuthorizationPolicy policy;
    private final OrganizationRepository organizations;
    private final DirectoryConnectionRepository connections;
    private final DirectoryGroupRepository groups;
    private final DirectoryReconciliationRepository reconciliationSources;
    private final DirectoryProvisioningProperties directorySettings;
    private final FeishuDirectoryProperties feishuSettings;
    private final OrganizationMembershipRepository memberships;
    private final NamespaceRepository namespaces;
    private final NamespaceEntitlementRepository entitlements;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final PlatformTransactionManager transactionManager;
    private final EntityManager entityManager;
    private final ObjectMapper mapper;
    private final Clock clock;

    public NamespaceEntitlementAppService(
            OrganizationAuthorizationService authorization,
            OrganizationAuthorizationPolicy policy,
            OrganizationRepository organizations,
            DirectoryConnectionRepository connections,
            DirectoryGroupRepository groups,
            DirectoryReconciliationRepository reconciliationSources,
            DirectoryProvisioningProperties directorySettings,
            FeishuDirectoryProperties feishuSettings,
            OrganizationMembershipRepository memberships,
            NamespaceRepository namespaces,
            NamespaceEntitlementRepository entitlements,
            AuditLogService audit,
            RequestIdAccessor requestIds,
            PlatformTransactionManager transactionManager,
            EntityManager entityManager,
            ObjectMapper mapper,
            Clock clock
    ) {
        this.authorization = authorization;
        this.policy = policy;
        this.organizations = organizations;
        this.connections = connections;
        this.groups = groups;
        this.reconciliationSources = reconciliationSources;
        this.directorySettings = directorySettings;
        this.feishuSettings = feishuSettings;
        this.memberships = memberships;
        this.namespaces = namespaces;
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
                requireActiveOrganization(organizationId);
                DirectoryConnection connection = requireActiveConnection(
                        organizationId, request.connectionId());
                requireGroup(connection, request.externalGroupId());
                Namespace namespace = requireTeamNamespace(request.namespaceId());
                requireNamespaceAuthority(actor, namespace, request.namespaceRole(),
                        actorNamespaceRoles, platformRoles);
                var existing = entitlements.findMappingByGroup(
                        organizationId, connection.getId(), request.externalGroupId(), namespace.getId());
                if (existing.isPresent()) {
                    Mapping previous = existing.get();
                    if (previous.status() != NamespaceEntitlementMappingStatus.ARCHIVED) {
                        throw new DomainConflictException("error.namespace.entitlement.mapping.duplicate");
                    }
                    Mapping restored = entitlements.reactivateMapping(
                            organizationId, previous.id(), request.namespaceRole(), actor, clock.instant());
                    record(actor, "NAMESPACE_ENTITLEMENT_MAPPING_REACTIVATED", organizationId, restored.id(),
                            detail(restored.connectionId(), restored.externalGroupId(), restored.namespaceId(),
                                    restored.namespaceRole()));
                    return mappingView(restored, actorNamespaceRoles, platformRoles);
                }
                Mapping mapping = entitlements.insertMapping(
                        UUID.randomUUID().toString(), organizationId, connection.getId(),
                        request.externalGroupId(), namespace.getId(), request.namespaceRole(),
                        actor, clock.instant());
                record(actor, "NAMESPACE_ENTITLEMENT_MAPPING_CREATED", organizationId, mapping.id(),
                        detail(connection.getId(), request.externalGroupId(), namespace.getId(),
                                request.namespaceRole()));
                return mappingView(mapping, actorNamespaceRoles, platformRoles);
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
                Mapping current = lockMapping(organizationId, mappingId);
                requireActiveMapping(current);
                Namespace currentNamespace = requireTeamNamespace(current.namespaceId());
                requireNamespaceAuthority(actor, currentNamespace, current.namespaceRole(),
                        actorNamespaceRoles, platformRoles);
                if (current.namespaceId().equals(request.namespaceId())
                        && current.namespaceRole() == request.namespaceRole()) {
                    return mappingView(current, actorNamespaceRoles, platformRoles);
                }
                Namespace namespace = requireTeamNamespace(request.namespaceId());
                requireNamespaceAuthority(actor, namespace, request.namespaceRole(),
                        actorNamespaceRoles, platformRoles);
                List<Grant> grants = entitlements.findActiveGrantsByMapping(mappingId);
                List<EntitlementChange> changes = grants.stream()
                        .map(grant -> change(ChangeAction.REMOVE, grant.userId(), null, grant))
                        .sorted(Comparator.comparing(EntitlementChange::userId))
                        .toList();
                Instant now = clock.instant();
                if (current.namespaceId().equals(namespace.getId())) {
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
                            mappingUpdateDetail(current, namespace.getId(), request.namespaceRole()));
                    return mappingView(updated, actorNamespaceRoles, platformRoles);
                }
                var target = entitlements.findMappingByGroup(organizationId, current.connectionId(),
                        current.externalGroupId(), namespace.getId());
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
                                current.externalGroupId(), namespace.getId(), request.namespaceRole(),
                                actor, now));
                record(actor, target.isPresent()
                                ? "NAMESPACE_ENTITLEMENT_MAPPING_REACTIVATED"
                                : "NAMESPACE_ENTITLEMENT_MAPPING_CREATED",
                        organizationId, replacement.id(),
                        detail(replacement.connectionId(), replacement.externalGroupId(),
                                replacement.namespaceId(), replacement.namespaceRole()));
                record(actor, "NAMESPACE_ENTITLEMENT_MAPPING_MOVED", organizationId, mappingId,
                        mappingMoveDetail(current, replacement));
                return mappingView(replacement, actorNamespaceRoles, platformRoles);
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
            Mapping current = lockMapping(organizationId, mappingId);
            if (current.status() == NamespaceEntitlementMappingStatus.ARCHIVED) {
                return mappingView(current, actorNamespaceRoles, platformRoles);
            }
            List<Grant> grants = entitlements.findActiveGrantsByMapping(mappingId);
            Map<Long, Namespace> grantNamespaces = new LinkedHashMap<>();
            for (Grant grant : grants) {
                grantNamespaces.computeIfAbsent(grant.namespaceId(), namespaceId ->
                        namespaces.findById(namespaceId).orElseThrow(() ->
                                new DomainNotFoundException(
                                        "error.namespace.entitlement.namespace.not-found")));
                requireNamespaceAuthority(
                        actor,
                        grantNamespaces.get(grant.namespaceId()),
                        grant.namespaceRole(),
                        actorNamespaceRoles,
                        platformRoles);
            }
            if (grants.isEmpty()) {
                Namespace namespace = namespaces.findById(current.namespaceId())
                        .orElseThrow(() -> new DomainNotFoundException(
                                "error.namespace.entitlement.namespace.not-found"));
                requireNamespaceAuthority(actor, namespace, current.namespaceRole(),
                        actorNamespaceRoles, platformRoles);
            }
            List<EntitlementChange> changes = grants.stream()
                    .map(grant -> change(ChangeAction.REMOVE, grant.userId(), null, grant))
                    .sorted(Comparator.comparing(EntitlementChange::userId))
                    .toList();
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
            Map<String, Grant> grantsByUser = grants.stream()
                    .collect(Collectors.toMap(Grant::userId, grant -> grant));
            for (EntitlementChange change : changes) {
                record(actor, "NAMESPACE_ENTITLEMENT_REVOKED", organizationId, change.userId(),
                        revocationDetail(grantsByUser.get(change.userId())));
            }
            entityManager.flush();
            return mappingView(archived, actorNamespaceRoles, platformRoles);
        });
    }

    public EntitlementMapping resume(
            String organizationId, String mappingId, String actor,
            Map<Long, NamespaceRole> actorNamespaceRoles, Set<String> platformRoles
    ) {
        requireOrganizationAuthority(
                organizationId, actor, MANAGE_NAMESPACE_ENTITLEMENTS, platformRoles);
        return inTransaction(() -> {
            Mapping current = lockMapping(organizationId, mappingId);
            if (current.status() == NamespaceEntitlementMappingStatus.ACTIVE) {
                return mappingView(current, actorNamespaceRoles, platformRoles);
            }
            if (current.status() == NamespaceEntitlementMappingStatus.ARCHIVED) {
                throw new DomainConflictException("error.namespace.entitlement.mapping.inactive");
            }
            requireActiveConnection(organizationId, current.connectionId());
            Namespace namespace = requireTeamNamespace(current.namespaceId());
            requireNamespaceAuthority(actor, namespace, current.namespaceRole(),
                    actorNamespaceRoles, platformRoles);
            Mapping updated = entitlements.changeMappingStatus(
                    organizationId, mappingId, NamespaceEntitlementMappingStatus.ACTIVE,
                    actor, clock.instant());
            record(actor, "NAMESPACE_ENTITLEMENT_MAPPING_RESUMED", organizationId, mappingId,
                    detail(current.connectionId(), current.externalGroupId(), current.namespaceId(),
                            current.namespaceRole()));
            return mappingView(updated, actorNamespaceRoles, platformRoles);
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
            Mapping mapping = lockMapping(organizationId, mappingId);
            requireActiveMapping(mapping);
            Namespace namespace = requireTeamNamespace(mapping.namespaceId());
            requireNamespaceAuthority(actor, namespace, mapping.namespaceRole(),
                    actorNamespaceRoles, platformRoles);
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
            return inTransaction(() -> applyLocked(
                    organizationId, mappingId, runId, actor, actorNamespaceRoles, platformRoles));
        } catch (ReplayRejectedException replay) {
            recordConflict(
                    organizationId, mappingId, runId, actor,
                    replay.original().messageCode(), true);
            throw replay.original();
        } catch (StaleRunException stale) {
            recordConflict(organizationId, mappingId, runId, actor, stale.getMessageKey());
            throw new DomainConflictException(stale.getMessageKey());
        } catch (DomainConflictException conflict) {
            recordConflict(organizationId, mappingId, runId, actor, conflict.messageCode());
            throw conflict;
        } catch (DomainBadRequestException invalidState) {
            recordConflict(organizationId, mappingId, runId, actor, invalidState.messageCode());
            throw invalidState;
        } catch (DomainNotFoundException missingState) {
            recordConflict(organizationId, mappingId, runId, actor, missingState.messageCode());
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

    private EntitlementRun applyLocked(
            String organizationId,
            String mappingId,
            String runId,
            String actor,
            Map<Long, NamespaceRole> actorNamespaceRoles,
            Set<String> platformRoles
    ) {
        Mapping mapping = lockMapping(organizationId, mappingId);
        Namespace namespace = namespaces.findLockedById(mapping.namespaceId())
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.entitlement.namespace.unsupported"));
        Run run = entitlements.findRun(organizationId, mappingId, runId)
                .orElseThrow(() -> new DomainNotFoundException("error.namespace.entitlement.run.not-found"));
        if ("APPLIED".equals(run.status()) || "NO_CHANGES".equals(run.status())) {
            try {
                requireActiveMapping(mapping);
                requireActiveNamespace(namespace);
                requireNamespaceAuthority(actor, namespace, mapping.namespaceRole(),
                        actorNamespaceRoles, platformRoles);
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
                actorNamespaceRoles, platformRoles);
        requireActiveConnection(organizationId, mapping.connectionId());
        if (!"PREVIEWED".equals(run.status())) {
            throw new DomainConflictException("error.namespace.entitlement.run.not-applicable");
        }
        if (run.expiresAt() == null || !clock.instant().isBefore(run.expiresAt())) {
            throw new StaleRunException("error.namespace.entitlement.run.expired");
        }
        if (mapping.revision() != run.mappingRevision()) {
            throw new StaleRunException("error.namespace.entitlement.stale");
        }
        Snapshot snapshot = snapshot(mapping);
        if (!snapshot.sourceRevision().equals(run.sourceRevision())
                || snapshot.namespaceRevision() != run.namespaceRevision()) {
            throw new StaleRunException("error.namespace.entitlement.stale");
        }
        List<EntitlementChange> expected = diff(mapping, snapshot);
        if (!expected.equals(runView(run).changes())) {
            throw new StaleRunException("error.namespace.entitlement.stale");
        }
        for (EntitlementChange change : expected) {
            if (change.action() == ChangeAction.REMOVE) {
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
        DirectoryConnection connection = lockActiveConnection(
                mapping.organizationId(), mapping.connectionId());
        DirectoryGroup group = groups.findByExternalId(
                        new Scope(mapping.organizationId(), connection.getId()), mapping.externalGroupId())
                .orElseThrow(() -> new DomainNotFoundException("error.namespace.entitlement.group.not-found"));
        String sourceRevision = "group:" + group.id() + ":" + group.revision()
                + (group.deleted() ? ":deleted" : "");
        if (group.deleted()) {
            return new Snapshot(
                    sourceRevision,
                    entitlements.namespaceRevision(mapping.namespaceId()),
                    Map.of());
        }
        List<String> membershipIds = groups.members(
                new Scope(mapping.organizationId(), connection.getId()), List.of(group.id()))
                .getOrDefault(group.id(), List.of()).stream().distinct().toList();
        Map<String, OrganizationMembership> membershipsById = membershipIds.isEmpty()
                ? Map.of()
                : memberships.findByOrganizationIdAndIdIn(mapping.organizationId(), membershipIds)
                        .stream()
                        .collect(Collectors.toMap(OrganizationMembership::getId, membership -> membership));
        Map<String, String> desired = new LinkedHashMap<>();
        for (String membershipId : membershipIds) {
            OrganizationMembership membership = membershipsById.get(membershipId);
            if (membership == null || membership.getUserId() == null
                    || membership.getStatus() != OrganizationMembershipStatus.ACTIVE) {
                continue;
            }
            desired.put(membership.getUserId(), displayName(membership));
        }
        return new Snapshot(
                sourceRevision,
                entitlements.namespaceRevision(mapping.namespaceId()),
                desired);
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
        changes.sort(Comparator.comparing(EntitlementChange::action)
                .thenComparing(EntitlementChange::userId));
        return List.copyOf(changes);
    }

    private EntitlementChange change(
            ChangeAction action, String userId, String displayName, Mapping mapping
    ) {
        return new EntitlementChange(action, userId, displayName,
                mapping.namespaceId(), mapping.namespaceRole());
    }

    private EntitlementChange change(
            ChangeAction action, String userId, String displayName, Grant grant
    ) {
        return new EntitlementChange(action, userId, displayName,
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
            Mapping current = lockMapping(organizationId, mappingId);
            requireActiveMapping(current);
            Namespace namespace = requireTeamNamespace(current.namespaceId());
            requireNamespaceAuthority(actor, namespace, current.namespaceRole(),
                    actorNamespaceRoles, platformRoles);
            Mapping updated = entitlements.changeMappingStatus(
                    organizationId, mappingId, status, actor, clock.instant());
            record(actor, "NAMESPACE_ENTITLEMENT_MAPPING_" + status.name(),
                    organizationId, mappingId,
                    detail(current.connectionId(), current.externalGroupId(), current.namespaceId(),
                            current.namespaceRole()));
            return mappingView(updated, actorNamespaceRoles, platformRoles);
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
        if (isSuperAdmin(platformRoles)) {
            return true;
        }
        NamespaceRole actorRole = actorNamespaceRoles == null
                ? null
                : actorNamespaceRoles.get(mapping.namespaceId());
        return isNamespaceAdmin(actorRole)
                && (mapping.namespaceRole() != NamespaceRole.OWNER || actorRole == NamespaceRole.OWNER);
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
            case SCIM_2_0 -> directorySettings.isGroupsEnabled()
                    && directorySettings.allows(connection.getOrganizationId());
            case FEISHU -> feishuSettings.allows(connection.getOrganizationId())
                    && reconciliationSources.find(new Scope(
                            connection.getOrganizationId(), connection.getId()))
                    .map(source -> source.appId().equals(feishuSettings.getAppId()))
                    .orElse(false);
        };
    }

    private void requireGroupProjectionCapability(DirectoryConnection connection) {
        if (!supportsGroupProjection(connection)) {
            throw new DomainConflictException(
                    "error.namespace.entitlement.source.unsupported");
        }
    }

    private void requireActiveOrganization(String organizationId) {
        var organization = organizations.findById(organizationId)
                .orElseThrow(() -> new DomainNotFoundException("error.organization.not-found"));
        if (organization.getStatus() != OrganizationStatus.ACTIVE) {
            throw new DomainConflictException("error.organization.inactive");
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

    private Namespace requireTeamNamespace(Long namespaceId) {
        Namespace namespace = namespaces.findById(namespaceId)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.entitlement.namespace.unsupported"));
        if (namespace.getType() != NamespaceType.TEAM) {
            throw new DomainBadRequestException("error.namespace.entitlement.namespace.unsupported");
        }
        requireActiveNamespace(namespace);
        return namespace;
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
            String sourceRevision,
            long namespaceRevision,
            Map<String, String> desired
    ) {}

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
