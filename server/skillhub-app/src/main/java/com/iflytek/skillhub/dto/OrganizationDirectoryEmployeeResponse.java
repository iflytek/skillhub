package com.iflytek.skillhub.dto;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.dto.OrganizationDirectoryEmployeeSummary.PendingRegistration;
import io.swagger.v3.oas.annotations.media.Schema;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record OrganizationDirectoryEmployeeResponse(
        @Schema(requiredMode = REQUIRED) String membershipId,
        String displayName,
        @Schema(requiredMode = REQUIRED) DirectoryConnectionProtocol source,
        @Schema(requiredMode = REQUIRED) OrganizationMembershipStatus membershipStatus,
        @Schema(requiredMode = REQUIRED) boolean oidcLinked,
        PendingRegistration pendingRegistration,
        @Schema(requiredMode = REQUIRED) boolean registrationAllowed,
        String directoryConnectionId
) {}
