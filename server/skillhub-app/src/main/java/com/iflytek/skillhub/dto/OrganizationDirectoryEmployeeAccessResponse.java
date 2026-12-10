package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementGrantStatus;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementMappingStatus;
import com.iflytek.skillhub.dto.NamespaceEntitlementResponses.ChangeAction;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

public record OrganizationDirectoryEmployeeAccessResponse(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<Group> groups,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<NamespaceAccess> namespaces,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean groupsUnavailable,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean namespacesUnavailable
) {
    @Schema(name = "OrganizationDirectoryEmployeeGroup")
    public record Group(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String id,
            String displayName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) DirectoryConnectionProtocol source
    ) {}

    @Schema(name = "OrganizationDirectoryEmployeeNamespaceAccess")
    public record NamespaceAccess(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String namespaceSlug,
            String namespaceDisplayName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<DirectoryAccess> directory,
            NamespaceRole manualRole,
            NamespaceRole effectiveRole,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean canManageOwnership
    ) {}

    @Schema(name = "OrganizationDirectoryEmployeeDirectoryAccess")
    public record DirectoryAccess(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String mappingId,
            String groupDisplayName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) NamespaceEntitlementMappingStatus mappingStatus,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) NamespaceRole role,
            NamespaceEntitlementGrantStatus grantStatus,
            NamespaceRole grantedRole,
            @JsonInclude(JsonInclude.Include.NON_NULL)
            Boolean firstLoginApprovalPending,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean currentGroupMember,
            String latestRunId,
            String latestRunStatus,
            Instant lastAppliedAt,
            ChangeAction pendingAction,
            Boolean previewExpired,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean canManage
    ) {}
}
