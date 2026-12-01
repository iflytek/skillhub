package com.iflytek.skillhub.infra.jpa;

import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRequest;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverRequestRepository;
import com.iflytek.skillhub.domain.skill.handover.SkillHandoverStatus;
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

    public JpaSkillHandoverRequestRepositoryAdapter(SkillHandoverRequestJpaRepository delegate) {
        this.delegate = delegate;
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
        return delegate.findLockedById(id);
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
