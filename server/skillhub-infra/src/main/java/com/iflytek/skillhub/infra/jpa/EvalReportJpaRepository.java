package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.eval.EvalReport;
import com.iflytek.skillhub.domain.eval.EvalReportRepository;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * JPA-backed repository adapter for {@link EvalReport}.
 */
@Repository
public interface EvalReportJpaRepository extends JpaRepository<EvalReport, Long>,
        EvalReportRepository {

    @Override
    Optional<EvalReport> findByTaskId(Long taskId);
}
