package com.iflytek.skillhub.domain.eval;

import java.util.Optional;

/**
 * Domain repository port for immutable {@link EvalReport} records.
 */
public interface EvalReportRepository {

    EvalReport save(EvalReport report);

    Optional<EvalReport> findById(Long id);

    Optional<EvalReport> findByTaskId(Long taskId);
}
