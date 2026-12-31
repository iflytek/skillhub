package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.domain.eval.EvalTaskRepository;
import com.iflytek.skillhub.domain.eval.EvalTaskStatus;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * JPA-backed repository adapter for {@link EvalTask}.
 *
 * <p>The row-lock query uses explicit {@code FOR UPDATE} SQL for H2 PostgreSQL
 * compatibility, matching {@link ValidationRunJpaRepository} and {@link SkillVersionJpaRepository}.
 */
@Repository
public interface EvalTaskJpaRepository extends JpaRepository<EvalTask, Long>,
        EvalTaskRepository {

    @Override
    @Query(value = "SELECT * FROM eval_task WHERE id = :id FOR UPDATE", nativeQuery = true)
    Optional<EvalTask> findByIdForUpdate(@Param("id") Long id);

    @Override
    List<EvalTask> findBySkillIdOrderByCreatedAtDesc(Long skillId);

    @Query("SELECT t FROM EvalTask t WHERE t.status IN :statuses AND t.id > :afterId ORDER BY t.id ASC")
    List<EvalTask> queryBatchByStatusInAfterId(@Param("statuses") Collection<EvalTaskStatus> statuses,
                                               @Param("afterId") long afterId,
                                               Pageable pageable);

    @Query("SELECT t FROM EvalTask t WHERE t.status IN :statuses AND t.createdAt < :cutoff "
            + "AND t.id > :afterId ORDER BY t.id ASC")
    List<EvalTask> queryBatchByStatusInAndCreatedAtBeforeAfterId(@Param("statuses") Collection<EvalTaskStatus> statuses,
                                                                 @Param("cutoff") Instant cutoff,
                                                                 @Param("afterId") long afterId,
                                                                 Pageable pageable);

    @Override
    default List<EvalTask> findBatchByStatusInAfterId(Collection<EvalTaskStatus> statuses,
                                                      long afterId,
                                                      int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 1_000));
        return queryBatchByStatusInAfterId(statuses, afterId, PageRequest.of(0, safeLimit));
    }

    @Override
    default List<EvalTask> findBatchByStatusInAndCreatedAtBeforeAfterId(Collection<EvalTaskStatus> statuses,
                                                                        Instant cutoff,
                                                                        long afterId,
                                                                        int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 1_000));
        return queryBatchByStatusInAndCreatedAtBeforeAfterId(
                statuses, cutoff, afterId, PageRequest.of(0, safeLimit));
    }
}
