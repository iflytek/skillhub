package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRequest;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRequestRepository;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
@Primary
public class JpaSkillHandoverRequestRepositoryAdapter implements SkillHandoverRequestRepository {

    private final SkillHandoverRequestJpaRepository delegate;
    private final EntityManager entityManager;

    public JpaSkillHandoverRequestRepositoryAdapter(SkillHandoverRequestJpaRepository delegate,
                                                    EntityManager entityManager) {
        this.delegate = delegate;
        this.entityManager = entityManager;
    }

    @Override
    public SkillHandoverRequest save(SkillHandoverRequest request) {
        return delegate.save(request);
    }

    @Override
    public Optional<SkillHandoverRequest> findById(Long id) {
        return delegate.findById(id);
    }

    @Override
    public Optional<com.iflytek.skillhub.domain.skill.handover.SkillHandoverRouting> findRoutingById(Long id) {
        return delegate.findRoutingById(id);
    }

    @Override
    public Optional<SkillHandoverRequest> findLockedById(Long id) {
        // A preview loaded earlier in this transaction may already be stale; locking it directly
        // makes Hibernate throw StaleObjectStateException. Refresh under the lock instead, so the
        // caller sees the row as it now is and never locks a version another transaction replaced.
        Optional<SkillHandoverRequest> existing = delegate.findById(id);
        if (existing.isEmpty()) {
            return existing;
        }
        SkillHandoverRequest request = existing.get();
        entityManager.refresh(request, LockModeType.PESSIMISTIC_WRITE);
        return Optional.of(request);
    }

    @Override
    public Optional<SkillHandoverRequest> findPendingBySkillId(Long skillId) {
        return delegate.findBySkillIdAndStatus(skillId, SkillHandoverStatus.PENDING);
    }

    @Override
    public List<SkillHandoverRequest> findPendingByRecipient(String userId) {
        return delegate.findByToUserIdAndStatus(userId, SkillHandoverStatus.PENDING);
    }

    @Override
    public Page<SkillHandoverRequest> findPageByRecipient(String userId, Pageable pageable) {
        return delegate.findByToUserId(userId, pageable);
    }

    @Override
    public Page<SkillHandoverRequest> findPageByInitiator(String userId, Pageable pageable) {
        return delegate.findByInitiatedBy(userId, pageable);
    }

    @Override
    public List<SkillHandoverRequest> findPendingByNamespaceAndUserInvolved(Long namespaceId, String userId) {
        return delegate.findPendingByNamespaceAndUserInvolved(namespaceId, userId);
    }

    @Override
    public List<SkillHandoverRequest> findPendingByUserInvolved(String userId) {
        return delegate.findPendingByUserInvolved(userId);
    }

    @Override
    public List<SkillHandoverRequest> findDue(Instant now, int limit) {
        return delegate.findDue(now, PageRequest.of(0, limit));
    }
}
