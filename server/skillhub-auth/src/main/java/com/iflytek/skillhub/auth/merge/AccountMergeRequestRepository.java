package com.iflytek.skillhub.auth.merge;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * JPA repository for pending account-merge requests between two platform identities.
 */
@Repository
public interface AccountMergeRequestRepository extends JpaRepository<AccountMergeRequest, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<AccountMergeRequest> findByIdAndPrimaryUserId(Long id, String primaryUserId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select request from AccountMergeRequest request where request.id = :id")
    Optional<AccountMergeRequest> findLockedById(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<AccountMergeRequest> findBySecondaryUserIdAndStatus(String secondaryUserId, String status);

    boolean existsBySecondaryUserIdAndStatus(String secondaryUserId, String status);

    @Query("""
            select r from AccountMergeRequest r
             where (r.primaryUserId = :actor or r.secondaryUserId = :actor)
               and r.status in ('PENDING', 'VERIFIED') and r.tokenExpiresAt > :now
             order by r.id desc
            """)
    java.util.List<AccountMergeRequest> findOpen(@Param("actor") String actor, @Param("now") java.time.Instant now);

}
