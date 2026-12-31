package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.eval.EvalDataset;
import com.iflytek.skillhub.domain.eval.EvalDatasetRepository;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * JPA-backed repository adapter for {@link EvalDataset}.
 */
@Repository
public interface EvalDatasetJpaRepository extends JpaRepository<EvalDataset, Long>,
        EvalDatasetRepository {

    @Override
    List<EvalDataset> findBySkillIdOrderByCreatedAtDesc(Long skillId);
}
