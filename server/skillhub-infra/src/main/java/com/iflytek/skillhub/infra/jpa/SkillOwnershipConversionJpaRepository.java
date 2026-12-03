package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.skill.conversion.SkillConversionEventStatus;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversion;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * Rows of removal events and their conversion items.
 *
 * <p>Registration is a set-based {@code INSERT ... SELECT} inside the removal transaction, so a
 * member with many Skills does not turn removal into an unbounded loop (REQ-DEP-08, REQ-DEP-09).
 */
public interface SkillOwnershipConversionJpaRepository
        extends JpaRepository<SkillOwnershipConversion, Long> {

    @Query("select c from SkillOwnershipConversion c "
            + "where c.namespaceId = :namespaceId "
            + "and c.status = com.iflytek.skillhub.domain.skill.conversion.SkillConversionEventStatus.PENDING "
            + "order by c.id desc")
    List<SkillOwnershipConversion> findUnfinishedByNamespace(@Param("namespaceId") Long namespaceId,
                                                             Pageable pageable);

    @Query("select count(c) > 0 from SkillOwnershipConversion c where c.namespaceId = :namespaceId "
            + "and c.status = com.iflytek.skillhub.domain.skill.conversion.SkillConversionEventStatus.PENDING")
    boolean existsUnfinishedByNamespace(@Param("namespaceId") Long namespaceId);

    /**
     * One item per user-owned Skill the removed user owns in the namespace. Global copies follow
     * their source, so they are excluded here (REQ-OM-05).
     */
    @Modifying
    @Query(value = """
            INSERT INTO skill_ownership_conversion_item
                (conversion_id, skill_id, namespace_id, responsibility, ownership_revision, status)
            SELECT :conversionId, s.id, s.namespace_id, 'OWNER', s.ownership_revision, 'PENDING'
              FROM skill s
             WHERE s.namespace_id = :namespaceId
               AND s.ownership_type = 'USER'
               AND s.owner_id = :removedUserId
               AND s.source_skill_id IS NULL
            ON CONFLICT (conversion_id, skill_id, responsibility) DO NOTHING
            """, nativeQuery = true)
    int insertOwnedItems(@Param("conversionId") Long conversionId,
                         @Param("namespaceId") Long namespaceId,
                         @Param("removedUserId") String removedUserId);

    /** One item per maintainer assignment the removed user holds in the namespace. */
    @Modifying
    @Query(value = """
            INSERT INTO skill_ownership_conversion_item
                (conversion_id, skill_id, namespace_id, responsibility, ownership_revision, status)
            SELECT :conversionId, s.id, s.namespace_id, 'MAINTAINER', s.ownership_revision, 'PENDING'
              FROM skill s
             WHERE s.namespace_id = :namespaceId
               AND s.ownership_type = 'NAMESPACE'
               AND s.maintainer_id = :removedUserId
               AND s.source_skill_id IS NULL
            ON CONFLICT (conversion_id, skill_id, responsibility) DO NOTHING
            """, nativeQuery = true)
    int insertMaintainerItems(@Param("conversionId") Long conversionId,
                              @Param("namespaceId") Long namespaceId,
                              @Param("removedUserId") String removedUserId);

    @Query("select c from SkillOwnershipConversion c where c.id = :id")
    Optional<SkillOwnershipConversion> findEventById(@Param("id") Long id);

    @Modifying(flushAutomatically = true)
    @Query(value = """
            UPDATE skill_ownership_conversion
               SET status = 'COMPLETED',
                   updated_at = CURRENT_TIMESTAMP
             WHERE id = :id
               AND NOT EXISTS (
                     SELECT 1
                       FROM skill_ownership_conversion_item i
                      WHERE i.conversion_id = :id
                        AND i.status IN ('PENDING', 'FAILED')
               )
            """, nativeQuery = true)
    int completeIfFinished(@Param("id") Long id);
}
