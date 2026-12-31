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
     * Keyset-paginated lookup of tasks in {@code statuses} with {@code id > afterId}, ordered by
     * {@code id ASC} and capped to {@code limit} rows for bounded startup reconciliation.
     */
    List<EvalTask> findBatchByStatusInAfterId(Collection<EvalTaskStatus> statuses, long afterId, int limit);

    /**
     * Keyset-paginated lookup of tasks in {@code statuses} created before {@code cutoff} with
     * {@code id > afterId}, ordered by {@code id ASC} and capped to {@code limit} rows for
     * bounded stale-task sweeping.
     */
    List<EvalTask> findBatchByStatusInAndCreatedAtBeforeAfterId(Collection<EvalTaskStatus> statuses,
                                                                Instant cutoff,
                                                                long afterId,
                                                                int limit);
}
