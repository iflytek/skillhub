package com.iflytek.skillhub.domain.skill.handover;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Persistence contract for handover requests. Delivery 2b exposes only the operations the service
 * currently needs; recipient listings and the expiry sweep add their own queries when implemented.
 */
public interface SkillHandoverRequestRepository {

    SkillHandoverRequest save(SkillHandoverRequest request);

    Optional<SkillHandoverRequest> findById(Long id);

    /** Loads the request with a write lock so a second decision waits for the first to commit. */
    Optional<SkillHandoverRequest> findLockedById(Long id);

    Optional<SkillHandoverRequest> findPendingBySkillId(Long skillId);

    List<SkillHandoverRequest> findPendingByRecipient(String userId);

    List<SkillHandoverRequest> findPendingByNamespaceAndUserInvolved(Long namespaceId, String userId);

    List<SkillHandoverRequest> findPendingByUserInvolved(String userId);

    /** Pending requests whose expiry time has passed, at most {@code limit} rows. */
    List<SkillHandoverRequest> findDue(Instant now, int limit);
}
