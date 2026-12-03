package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.skill.conversion.SkillConversionItemStatus;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionItem;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/** Recorded conversion items; each row is idempotent by status (REQ-DEP-09). */
public interface SkillOwnershipConversionItemJpaRepository
        extends JpaRepository<SkillOwnershipConversionItem, Long> {

    List<SkillOwnershipConversionItem> findByConversionIdOrderByIdAsc(Long conversionId);

    long countByConversionIdAndStatus(Long conversionId, SkillConversionItemStatus status);

    @Query("select count(i) from SkillOwnershipConversionItem i where i.conversionId = :conversionId "
            + "and i.status in (com.iflytek.skillhub.domain.skill.conversion.SkillConversionItemStatus.PENDING, "
            + "com.iflytek.skillhub.domain.skill.conversion.SkillConversionItemStatus.FAILED)")
    long countUnfinishedByConversionId(@Param("conversionId") Long conversionId);

    @Query("select i from SkillOwnershipConversionItem i "
            + "where i.status in (com.iflytek.skillhub.domain.skill.conversion.SkillConversionItemStatus.PENDING, "
            + "com.iflytek.skillhub.domain.skill.conversion.SkillConversionItemStatus.FAILED) "
            + "order by i.id asc")
    List<SkillOwnershipConversionItem> findProcessable(Pageable pageable);

    @Query("select i from SkillOwnershipConversionItem i "
            + "where i.status = com.iflytek.skillhub.domain.skill.conversion.SkillConversionItemStatus.PENDING "
            + "and i.skillId = :skillId")
    List<SkillOwnershipConversionItem> findPendingBySkillId(@Param("skillId") Long skillId);

    @Query("select i from SkillOwnershipConversionItem i where i.id = :id")
    Optional<SkillOwnershipConversionItem> findItemById(@Param("id") Long id);
}
