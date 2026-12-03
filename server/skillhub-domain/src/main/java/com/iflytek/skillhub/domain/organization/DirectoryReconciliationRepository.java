package com.iflytek.skillhub.domain.organization;

import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Stores source configuration and previews under the owning directory connection. */
public interface DirectoryReconciliationRepository {

    record Source(String connectionId, String appId, String groupId, long revision, String scopeFingerprint) {}

    record Run(String id, String status, long authorityVersion, long sourceRevision, Instant createdAt, String payload) {}

    Optional<Source> find(Scope scope);

    List<Source> list(String organizationId);

    void insert(Scope scope, String appId, String groupId);

    void advance(Scope scope, String scopeFingerprint);

    Optional<Run> findRun(Scope scope, String runId);

    List<Run> listRuns(Scope scope);

    void insertRun(Scope scope, Run run);

    void markApplied(Scope scope, String runId);
}
