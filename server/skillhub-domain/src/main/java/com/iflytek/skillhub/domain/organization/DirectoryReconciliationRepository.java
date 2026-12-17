package com.iflytek.skillhub.domain.organization;

import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Stores source configuration and previews under the owning directory connection. */
public interface DirectoryReconciliationRepository {

    record Source(String connectionId, String appId, String groupId, long revision, String scopeFingerprint,
                  String profile, Integer intervalMinutes, Instant nextAt, Instant leaseUntil, long generation,
                  Instant lastReadAt, Instant lastAppliedAt, Long durationMs, int failures, String alert,
                  Instant alertSince, boolean retryable, Integer memberCount) {}

    record Receipt(String connectionId, Instant receivedAt, int httpStatus) {}

    record Run(String id, String status, long authorityVersion, long sourceRevision, Instant createdAt, String payload) {}

    Optional<Source> find(Scope scope);

    List<Source> list(String organizationId);

    void insert(Scope scope, String appId, String groupId, String profile, String fingerprint, int count);

    void schedule(Scope scope, Integer minutes, Instant next);

    List<Scope> due();

    long claim(Scope scope);

    boolean ownsLease(Scope scope, long generation);

    void release(Scope scope, long generation);

    void publish(Scope scope, Instant at, long durationMs, String alert, boolean retryable,
                 Instant next, Integer count, String fingerprint);

    void advance(Scope scope, Instant appliedAt);

    List<Receipt> receipts(String organizationId);

    void receive(Scope scope, Instant receivedAt, int httpStatus);

    Optional<Run> findRun(Scope scope, String runId);

    List<Run> listRuns(Scope scope);

    void insertRun(Scope scope, Run run);

    void markApplied(Scope scope, String runId);
}
