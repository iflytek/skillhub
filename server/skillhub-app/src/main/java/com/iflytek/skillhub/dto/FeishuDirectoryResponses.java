package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.domain.organization.DirectoryConnectionStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

public final class FeishuDirectoryResponses {
    private FeishuDirectoryResponses() {}

    public record FeishuDirectoryIndex(boolean enabled, List<FeishuDirectorySource> sources) {}

    public record FeishuDirectorySource(String id, String groupId, DirectoryConnectionStatus status) {}

    public record FeishuDirectorySourceRequest(
            @NotBlank @Size(max = 128) @Pattern(regexp = "[A-Za-z0-9_-]+") String groupId
    ) {}

    public enum RunStatus { READY, NO_CHANGES, APPLIED, FAILED }
    public enum Action { ADD, UPDATE, REMOVE }
    public enum Resource { GROUP, USER, MEMBERSHIP }

    public record FeishuDirectoryChange(Action action, Resource resource, String label) {}

    public record FeishuDirectoryRun(
            String id, RunStatus status, Instant createdAt, String groupName,
            List<FeishuDirectoryChange> changes, String errorCode
    ) {}
}
