package com.iflytek.skillhub.dto;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionStatus;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionStatus;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementMappingStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record OrganizationOnboardingOverviewResponse(
        Login login,
        Domains domains,
        Directory directory,
        FirstLogin firstLogin,
        Entitlements entitlements,
        Policy policy,
        List<Goal> goals
) {
    public OrganizationOnboardingOverviewResponse(Login login, Domains domains, Directory directory,
                                                   FirstLogin firstLogin, Entitlements entitlements) {
        this(login, domains, directory, firstLogin, entitlements, null, List.of());
    }

    public OrganizationOnboardingOverviewResponse(Login login, Domains domains, Directory directory,
                                                   FirstLogin firstLogin, Entitlements entitlements, Policy policy) {
        this(login, domains, directory, firstLogin, entitlements, policy, List.of());
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "OrganizationOnboardingOverviewGoal")
    public record Goal(
            @Schema(requiredMode = REQUIRED) String key,
            @Schema(requiredMode = REQUIRED) String status,
            String blocker,
            String nextStep,
            @Schema(requiredMode = REQUIRED) boolean canManage
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "OrganizationOnboardingOverviewPolicy")
    public record Policy(
            @Schema(requiredMode = REQUIRED) String state,
            @Schema(requiredMode = REQUIRED) boolean required,
            String suspendedReason,
            Instant suspendedAt,
            Instant updatedAt,
            @Schema(requiredMode = REQUIRED) long version
    ) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "OrganizationOnboardingOverviewDomains")
    public record Domains(@Schema(requiredMode = REQUIRED) boolean unavailable, Long enabledCount) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "OrganizationOnboardingOverviewLogin")
    public record Login(
            @Schema(requiredMode = REQUIRED) boolean unavailable,
            Boolean available,
            Boolean canManage,
            Boolean canRotateSecrets,
            String shareableOrganizationSlug,
            List<Connection> connections
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "OrganizationOnboardingOverviewConnection")
    public record Connection(
            @Schema(requiredMode = REQUIRED) String id,
            @Schema(requiredMode = REQUIRED) String displayName,
            @Schema(requiredMode = REQUIRED) LoginConnectionStatus status,
            @Schema(requiredMode = REQUIRED) boolean activeRevisionTested,
            @Schema(requiredMode = REQUIRED) LoginProtocol protocol,
            @Schema(requiredMode = REQUIRED) boolean publiclyAvailable,
            Long activeRevisionNumber,
            @Schema(requiredMode = REQUIRED) ActiveProbeStatus activeProbeStatus,
            Instant activeRevisionLastSuccessfulLoginAt,
            Instant lastSuccessfulLoginAt,
            Instant activeProbeAt,
            String activeProbeRequestId,
            String activeProbeMaskedSubject,
            Instant certificateExpiresAt,
            Boolean certificateExpiringSoon
    ) {
        public Connection(String id, String displayName, LoginConnectionStatus status,
                          boolean activeRevisionTested, LoginProtocol protocol, boolean publiclyAvailable,
                          Long activeRevisionNumber, ActiveProbeStatus activeProbeStatus,
                          Instant activeRevisionLastSuccessfulLoginAt, Instant lastSuccessfulLoginAt) {
            this(id, displayName, status, activeRevisionTested, protocol, publiclyAvailable, activeRevisionNumber,
                    activeProbeStatus, activeRevisionLastSuccessfulLoginAt, lastSuccessfulLoginAt,
                    null, null, null, null, false);
        }
    }

    public enum LoginProtocol { OIDC, LDAP, CAS, SAML, DINGTALK, WECOM, GATEWAY }

    public enum ActiveProbeStatus { SUCCEEDED, FAILED, UNTESTED }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "OrganizationOnboardingOverviewDirectory")
    public record Directory(
            @Schema(requiredMode = REQUIRED) boolean unavailable,
            Boolean scimEnabled,
            Boolean feishuEnabled,
            Boolean canManage,
            Boolean canRotateSecrets,
            List<Source> sources
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "OrganizationOnboardingOverviewSource")
    public record Source(
            @Schema(requiredMode = REQUIRED) String id,
            @Schema(requiredMode = REQUIRED) DirectoryConnectionProtocol protocol,
            @Schema(requiredMode = REQUIRED) DirectoryConnectionStatus status,
            Boolean hasReceivedMembers,
            FeishuDirectoryResponses.RunStatus latestRunStatus,
            Instant latestRunAt,
            Boolean pullEnabled,
            Instant lastReadAt,
            Instant lastAppliedAt,
            Instant nextAt,
            Instant receivedAt,
            Integer httpStatus
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "OrganizationOnboardingOverviewFirstLogin")
    public record FirstLogin(
            @Schema(requiredMode = REQUIRED) boolean unavailable,
            Boolean registrationEnabled,
            Long eligibleCount,
            Long pendingCount
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "OrganizationOnboardingOverviewEntitlements")
    public record Entitlements(
            @Schema(requiredMode = REQUIRED) boolean unavailable,
            Boolean canManage,
            List<Mapping> mappings
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "OrganizationOnboardingOverviewMapping")
    public record Mapping(
            @Schema(requiredMode = REQUIRED) String id,
            @Schema(requiredMode = REQUIRED) NamespaceEntitlementMappingStatus status,
            String groupDisplayName,
            String namespaceDisplayName,
            String namespaceSlug,
            String latestRunStatus,
            Instant lastAppliedAt,
            @Schema(requiredMode = REQUIRED) boolean manageable
    ) {}
}
