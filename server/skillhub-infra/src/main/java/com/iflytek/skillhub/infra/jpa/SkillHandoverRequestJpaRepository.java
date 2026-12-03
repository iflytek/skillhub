package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRequest;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface SkillHandoverRequestJpaRepository extends JpaRepository<SkillHandoverRequest, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from SkillHandoverRequest r where r.id = :id")
    Optional<SkillHandoverRequest> findLockedById(@Param("id") Long id);

    @Query("select new com.iflytek.skillhub.domain.skill.handover.SkillHandoverRouting(r.namespaceId, r.fromOwnerId, r.fromMaintainerId) "
            + "from SkillHandoverRequest r where r.id = :id")
    Optional<com.iflytek.skillhub.domain.skill.handover.SkillHandoverRouting> findRoutingById(@Param("id") Long id);

    Optional<SkillHandoverRequest> findBySkillIdAndStatus(Long skillId, SkillHandoverStatus status);

    List<SkillHandoverRequest> findByToUserIdAndStatus(String toUserId, SkillHandoverStatus status);

    Page<SkillHandoverRequest> findByToUserId(String toUserId, Pageable pageable);

    Page<SkillHandoverRequest> findByInitiatedBy(String initiatedBy, Pageable pageable);

    @Query("select r from SkillHandoverRequest r where r.status = com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus.PENDING and r.namespaceId = :namespaceId and (r.toUserId = :userId or r.initiatedBy = :userId or r.fromOwnerId = :userId or r.fromMaintainerId = :userId)")
    List<SkillHandoverRequest> findPendingByNamespaceAndUserInvolved(@Param("namespaceId") Long namespaceId,
                                                                     @Param("userId") String userId);

    @Query("select r from SkillHandoverRequest r where r.status = com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus.PENDING and (r.toUserId = :userId or r.initiatedBy = :userId or r.fromOwnerId = :userId or r.fromMaintainerId = :userId)")
    List<SkillHandoverRequest> findPendingByUserInvolved(@Param("userId") String userId);

    @Query("select r from SkillHandoverRequest r where r.status = com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus.PENDING and r.expiresAt <= :now order by r.expiresAt asc")
    List<SkillHandoverRequest> findDue(@Param("now") Instant now, Pageable pageable);
}
