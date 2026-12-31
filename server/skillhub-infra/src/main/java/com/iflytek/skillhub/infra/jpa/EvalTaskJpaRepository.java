package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.eval.EvalTask;
import com.iflytek.skillhub.domain.eval.EvalTaskRepository;
import com.iflytek.skillhub.domain.eval.EvalTaskStatus;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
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

    @Override
    @Query("SELECT t FROM EvalTask t WHERE t.status IN :statuses ORDER BY t.createdAt ASC, t.id ASC")
    List<EvalTask> findByStatusIn(@Param("statuses") Collection<EvalTaskStatus> statuses);

    @Override
    @Query("SELECT t FROM EvalTask t WHERE t.status IN :statuses AND t.createdAt < :cutoff ORDER BY t.createdAt ASC, t.id ASC")
    List<EvalTask> findByStatusInAndCreatedAtBefore(@Param("statuses") Collection<EvalTaskStatus> statuses,
                                                    @Param("cutoff") Instant cutoff);
}
