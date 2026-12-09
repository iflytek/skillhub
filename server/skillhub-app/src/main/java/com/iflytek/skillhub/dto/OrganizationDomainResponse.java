package com.iflytek.skillhub.dto;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.iflytek.skillhub.domain.organization.OrganizationDomain;
import com.iflytek.skillhub.domain.organization.OrganizationDomainStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record OrganizationDomainResponse(
        @Schema(requiredMode = REQUIRED) String id,
        @Schema(requiredMode = REQUIRED) String domain,
        @Schema(requiredMode = REQUIRED) OrganizationDomainStatus status,
        @Schema(requiredMode = REQUIRED) long version,
        @Schema(requiredMode = REQUIRED) boolean discoveryEnabled,
        @Schema(requiredMode = REQUIRED) boolean emailDiscoveryEligible,
        Instant challengeExpiresAt,
        Instant verifiedAt
) {
    public static OrganizationDomainResponse from(OrganizationDomain claim) {
        return new OrganizationDomainResponse(claim.getId(), claim.getDomain(), claim.getStatus(),
                claim.getVersion(), claim.isDiscoveryEnabled(), claim.isEmailDiscoveryEligible(),
                claim.getChallengeExpiresAt(), claim.getVerifiedAt());
    }
}
