package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class LdapSyncDtos {
    private LdapSyncDtos() {}

    public record Context(String organizationId, String connectionId, String loginConnectionId, String authority,
                          String subjectType, long version) {
        public Scope scope() { return new Scope(organizationId, connectionId); }
    }

    public record Plan(String localVersion, List<Change> changes) {}

    @Schema(name = "LdapSyncSecret")
    public record Secret(@NotBlank @Size(max = 4096) String password) {
        @Override public String toString() { return "Secret[redacted]"; }
    }

    @Schema(name = "LdapSyncIndex")
    public record Index(boolean enabled, List<Template> templates, List<Source> sources, boolean canManage,
            boolean canRotate, boolean canSuspendMembers, boolean canRegister,
            int minIntervalMinutes) {}

    @Schema(name = "LdapSyncTemplate")
    public record Template(String key, String type, String authority, String url, String baseDn,
            String groupBaseDn, List<String> loginAttributes,
            List<String> profileAttributes, List<String> memberAttributes,
            String stableAttribute, String groupIdAttribute, boolean supportsDisable,
            String loginConnectionId, String disableAttribute) {}

    @Schema(name = "LdapSyncConfig")
    public record Config(@NotBlank String template, @NotBlank @Size(max = 128) String name,
            @NotBlank String baseDn, @NotBlank String bindDn,
            @NotBlank String loginAttribute, @NotBlank String displayAttribute,
            String emailAttribute, String departmentAttribute,
            String employeeNumberAttribute, String groupBaseDn, String memberAttribute) {}

    @Schema(name = "LdapSyncSource")
    public record Source(String id, Config config, String status, long version, boolean hasSecret,
            boolean verified, String diagnostic, String sample, boolean canAutoSuspend,
            int intervalMinutes, boolean autoSuspend, Instant nextRun,
            Instant lastRead, Instant lastApplied, String loginConnectionId,
            Map<String, String> checks, String traceId) {}

    @Schema(name = "LdapSyncRun")
    public record Run(String id, String status, String trigger, Instant createdAt, Instant expiresAt,
            List<Change> changes, String diagnostic, int autoSuspended,
            int skippedNested, int excluded, List<String> selected,
            String scopeSummary, String actor, long version, int totalChanges,
            int appliedCount, Integer peopleCount, Integer groupCount) {}

    @Schema(name = "LdapSyncChange")
    public record Change(String id, String action, String label, String detail, String groupId,
            List<String> requires, boolean selectable) {}

    @Schema(name = "LdapSyncCandidate")
    public record Candidate(String membershipId, String label, String loginName, List<String> groups) {}

    @Schema(name = "LdapSyncEmployee")
    public record Employee(String membershipId, String label, boolean managed, String status,
            String referenceVersion) {}

    @Schema(name = "LdapSyncBatchRow")
    public record BatchRow(String membershipId, String label, String status) {}

    @Schema(name = "LdapSyncBatch")
    public record Batch(String id, List<BatchRow> rows, Instant expiresAt, boolean applied) {}

    @Schema(name = "LdapSyncCheck")
    public record Check(@NotNull String loginName) {}

    @Schema(name = "LdapSyncSchedule")
    public record Schedule(int intervalMinutes, boolean autoSuspend) {}

    @Schema(name = "LdapSyncApproval")
    public record Approval(@NotBlank String runId) {}

    @Schema(name = "LdapSyncSelection")
    public record Selection(@NotEmpty List<@NotBlank String> selected) {}

    @Schema(name = "LdapSyncMembers")
    public record Members(@NotEmpty List<@NotBlank String> membershipIds) {}

    @Schema(name = "LdapSyncUnlink")
    public record Unlink(@NotBlank String membershipId, @NotBlank String referenceVersion) {}
}
