package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol;
import com.iflytek.skillhub.domain.organization.DirectoryReconciliationRepository.Receipt;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

public final class FeishuDirectoryResponses {
    private FeishuDirectoryResponses() {}

    public record FeishuDirectoryIndex(boolean enabled, List<FeishuDirectorySource> sources,
                                       List<DirectoryPullProfile> profiles, boolean schedulingEnabled,
                                       List<Receipt> receipts) {}

    public record DirectoryPullProfile(String key, DirectoryConnectionProtocol protocol, String groupId) {}

    public record FeishuDirectorySource(String id, String groupId, DirectoryConnectionStatus status,
                                        DirectoryConnectionProtocol protocol, boolean available,
                                        Integer intervalMinutes, Instant nextAt, Instant lastReadAt,
                                        Instant lastAppliedAt, Long durationMs, int failures, boolean retryable,
                                        String alert, Instant alertSince, Integer memberCount) {}

    public record DirectoryScheduleRequest(@Min(15) @Max(10080) Integer minutes) {}

    public record DirectoryRemovalReview(String groupId, int originalMembers, int removedRelationships) {}

    public record FeishuDirectorySourceRequest(
            @NotBlank @Size(max = 128) @Pattern(regexp = "[A-Za-z0-9_-]+") String groupId
    ) {}

    public enum RunStatus { READY, NO_CHANGES, APPLIED, FAILED }
    public enum Action { ADD, UPDATE, REMOVE }
    public enum Resource { GROUP, USER, MEMBERSHIP }

    public record FeishuDirectoryChange(Action action, Resource resource, String label) {}

    public record FeishuDirectoryRun(
            String id, RunStatus status, Instant createdAt, String groupName,
            List<FeishuDirectoryChange> changes, String errorCode, Instant expiresAt, int originalMembers,
            int removedRelationships, boolean requiresRemovalReview, boolean scheduled
    ) {}
}
