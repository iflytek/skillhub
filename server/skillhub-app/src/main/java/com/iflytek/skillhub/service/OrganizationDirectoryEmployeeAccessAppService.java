package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_NAMESPACE_ENTITLEMENTS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_DIRECTORY_CONNECTIONS;

import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementMappingStatus;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationPolicy;
import com.iflytek.skillhub.dto.OrganizationDirectoryEmployeeAccessResponse;
import com.iflytek.skillhub.dto.OrganizationDirectoryEmployeeAccessResponse.DirectoryAccess;
import com.iflytek.skillhub.dto.OrganizationDirectoryEmployeeAccessResponse.NamespaceAccess;
import com.iflytek.skillhub.repository.OrganizationDirectoryEmployeeAccessQueryRepository;
import com.iflytek.skillhub.repository.OrganizationDirectoryEmployeeAccessQueryRepository.DirectoryEvidence;
import com.iflytek.skillhub.repository.OrganizationDirectoryEmployeeAccessQueryRepository.NamespaceEvidence;
import com.iflytek.skillhub.repository.OrganizationDirectoryEmployeeQueryRepository.Member;
import com.iflytek.skillhub.service.organization.NamespaceEntitlementAppService;
import com.iflytek.skillhub.service.organization.NamespaceEntitlementAppService.EmployeePreview;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OrganizationDirectoryEmployeeAccessAppService {
    private static final Logger log = LoggerFactory.getLogger(OrganizationDirectoryEmployeeAccessAppService.class);

    private final OrganizationDirectoryEmployeeView employees;
    private final OrganizationAuthorizationPolicy policy;
    private final OrganizationDirectoryEmployeeAccessQueryRepository access;
    private final NamespaceAccessService namespaceAccess;
    private final NamespaceEntitlementAppService entitlements;
    private final TransactionTemplate sectionRead;

    public OrganizationDirectoryEmployeeAccessAppService(
            OrganizationDirectoryEmployeeView employees, OrganizationAuthorizationPolicy policy,
            OrganizationDirectoryEmployeeAccessQueryRepository access, NamespaceAccessService namespaceAccess,
            NamespaceEntitlementAppService entitlements, PlatformTransactionManager transactionManager
    ) {
        this.employees = employees;
        this.policy = policy;
        this.access = access;
        this.namespaceAccess = namespaceAccess;
        this.entitlements = entitlements;
        this.sectionRead = new TransactionTemplate(transactionManager);
        this.sectionRead.setReadOnly(true);
        this.sectionRead.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.sectionRead.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public OrganizationDirectoryEmployeeAccessResponse get(
            String organizationId, String membershipId, String actorId, Map<Long, NamespaceRole> actorNamespaceRoles,
            Set<String> actorPlatformRoles
    ) {
        var organizationRoles = employees.requireAllowed(organizationId, actorId);
        Member member = employees.requireMember(organizationId, membershipId);
        boolean superAdmin = actorPlatformRoles != null && actorPlatformRoles.contains("SUPER_ADMIN");
        boolean canReadDirectory = superAdmin || policy.isAllowed(organizationRoles, VIEW_DIRECTORY_CONNECTIONS);
        if (!canReadDirectory) {
            return new OrganizationDirectoryEmployeeAccessResponse(List.of(), List.of(), false, false);
        }
        boolean canManageMappings = superAdmin || policy.isAllowed(organizationRoles, MANAGE_NAMESPACE_ENTITLEMENTS);
        var groups = readSection("groups", () -> access.groups(organizationId, member));
        var namespaces = readSection("namespaces", () -> namespaces(
                organizationId, member, actorNamespaceRoles, superAdmin, canManageMappings));
        return new OrganizationDirectoryEmployeeAccessResponse(groups == null ? List.of() : groups,
                namespaces == null ? List.of() : namespaces, groups == null, namespaces == null);
    }

    private List<NamespaceAccess> namespaces(String organizationId, Member member,
                                             Map<Long, NamespaceRole> actorRoles,
                                             boolean superAdmin, boolean canManageMappings) {
        var evidence = access.namespaces(organizationId, member, actorRoles.keySet(), superAdmin);
        if (evidence.isEmpty()) {
            return List.of();
        }
        Map<Long, NamespaceRole> employeeRoles = member.userId() == null
                ? Map.of() : namespaceAccess.rolesForUser(member.userId());
        Map<Long, NamespaceProjection> projections = new LinkedHashMap<>();
        Map<String, Boolean> availableSources = new HashMap<>();
        for (NamespaceEvidence row : evidence) {
            var namespace = projections.computeIfAbsent(row.id(), ignored -> new NamespaceProjection(row, new ArrayList<>()));
            if (row.directory() != null) {
                namespace.directory().add(directoryAccess(organizationId, member, row,
                        actorRoles.get(row.id()), superAdmin, canManageMappings, availableSources));
            }
        }
        return projections.values().stream().map(namespace -> {
            NamespaceEvidence row = namespace.evidence();
            NamespaceRole actorRole = actorRoles.get(row.id());
            boolean canManageOwnership = row.activeTeam()
                    && (actorRole == NamespaceRole.OWNER || actorRole == NamespaceRole.ADMIN);
            return new NamespaceAccess(row.slug(), row.displayName(), namespace.directory(), row.manualRole(),
                    employeeRoles.get(row.id()), canManageOwnership);
        }).toList();
    }

    private DirectoryAccess directoryAccess(String organizationId, Member member, NamespaceEvidence row,
                                            NamespaceRole actorRole, boolean superAdmin,
                                            boolean canManageMappings, Map<String, Boolean> availableSources) {
        DirectoryEvidence evidence = row.directory();
        boolean previewed = "PREVIEWED".equals(evidence.latestRunStatus());
        boolean canManageTarget = canManageMappings
                && entitlements.canManageTargetRole(evidence.role(), actorRole, superAdmin);
        boolean projectionAvailable = (previewed || evidence.runRevisionChanged() || canManageTarget || evidence.firstLoginApprovalPending())
                && row.activeTeam() && evidence.groupExists()
                && evidence.mappingStatus() == NamespaceEntitlementMappingStatus.ACTIVE
                && availableSources.computeIfAbsent(evidence.connectionId(),
                        connectionId -> entitlements.canProjectFrom(organizationId, connectionId));
        EmployeePreview preview = previewed && projectionAvailable
                ? entitlements.employeePreview(organizationId, evidence.mappingId(), evidence.latestRunId(),
                        member.userId(), member.membershipId())
                : null;
        boolean pendingApply = projectionAvailable
                && (evidence.runRevisionChanged() || (preview != null && preview.stale()));
        return new DirectoryAccess(evidence.mappingId(), evidence.groupDisplayName(), evidence.mappingStatus(),
                evidence.role(), evidence.grantStatus(), evidence.grantedRole(),
                evidence.firstLoginApprovalPending() && projectionAvailable ? true : null, evidence.currentGroupMember(),
                evidence.latestRunId(), pendingApply ? "PENDING_APPLY" : evidence.latestRunStatus(), evidence.lastAppliedAt(),
                preview == null ? null : preview.pendingAction(),
                preview == null ? null : preview.stale(), canManageTarget && projectionAvailable);
    }

    private <T> T readSection(String name, Supplier<T> projection) {
        try {
            return sectionRead.execute(transaction -> projection.get());
        } catch (DataAccessException | TransactionException failure) {
            log.warn("Organization directory employee access section {} unavailable ({})", name,
                    failure.getClass().getSimpleName());
            return null;
        }
    }

    private record NamespaceProjection(NamespaceEvidence evidence, List<DirectoryAccess> directory) {}
}
