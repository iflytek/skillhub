package com.iflytek.skillhub.domain.eval;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Domain repository port for {@link EvalTask} persistence and recovery queries.
 */
public interface EvalTaskRepository {

    EvalTask save(EvalTask task);

    Optional<EvalTask> findById(Long id);

    /**
     * Acquires a row-level lock on the target task. Callers must invoke this method
     * inside an active write transaction.
     */
    Optional<EvalTask> findByIdForUpdate(Long id);

    List<EvalTask> findBySkillIdOrderByCreatedAtDesc(Long skillId);

    /**
     * Finds tasks in the given statuses ordered deterministically by {@code createdAt ASC, id ASC}
     * for startup reconciliation.
     */
    List<EvalTask> findByStatusIn(Collection<EvalTaskStatus> statuses);

    /**
     * Finds tasks in the given statuses created before {@code cutoff}, ordered deterministically
     * by {@code createdAt ASC, id ASC} for stale-task cleanup.
     */
    List<EvalTask> findByStatusInAndCreatedAtBefore(Collection<EvalTaskStatus> statuses, Instant cutoff);
}
