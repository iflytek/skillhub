package com.iflytek.skillhub.domain.eval;

import java.util.List;
import java.util.Optional;

/**
 * Domain repository port for {@link EvalDataset} aggregates.
 */
public interface EvalDatasetRepository {

    EvalDataset save(EvalDataset dataset);

    Optional<EvalDataset> findById(Long id);

    List<EvalDataset> findBySkillIdOrderByCreatedAtDesc(Long skillId);
}
