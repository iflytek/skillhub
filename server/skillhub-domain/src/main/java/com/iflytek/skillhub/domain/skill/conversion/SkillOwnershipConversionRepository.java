package com.iflytek.skillhub.domain.skill.conversion;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;

/**
 * Persistence contract for removal events and their recorded conversion items (REQ-DEP-08,
 * REQ-DEP-09).
 */
public interface SkillOwnershipConversionRepository {

    SkillOwnershipConversion save(SkillOwnershipConversion conversion);

    Optional<SkillOwnershipConversion> findById(Long id);

    /**
     * A still-pending removal event for the same user and Namespace. Callers hold the user lock,
     * so concurrent lifecycle transitions can reuse this event instead of registering duplicates.
     */
    Optional<SkillOwnershipConversion> findPendingByNamespaceAndRemovedUser(
            Long namespaceId, String removedUserId);

    /**
     * Registers every responsibility the removed user held in the namespace as one item of the
     * given event, with a set-based insert and the revision seen at removal (REQ-DEP-08). Returns
     * how many items were created; a repeated call for the same event creates nothing.
     */
    int registerItems(Long conversionId, Long namespaceId, String removedUserId);

    Optional<SkillOwnershipConversionItem> findItemById(Long id);

    /** Items still needing work, oldest first, including ones a previous attempt failed. */
    List<SkillOwnershipConversionItem> findProcessableItems(int limit);

    /** Every item of one event, for progress display. */
    List<SkillOwnershipConversionItem> findItemsByConversionId(Long conversionId);

    /** Unfinished events of one namespace, newest first. */
    Page<SkillOwnershipConversion> findUnfinishedByNamespace(Long namespaceId, Pageable pageable);

    long countPendingItems(Long conversionId);

    /** Writes back one item's new status. */
    SkillOwnershipConversionItem saveItem(SkillOwnershipConversionItem item);

    /**
     * A still-pending item of any removal event that records {@code userId} holding
     * {@code responsibility} for this Skill. The caller compares the recorded revision itself.
     */
    Optional<SkillConversionRestriction> findPendingRestriction(Long skillId,
                                                                String userId,
                                                                SkillConversionResponsibility responsibility);
}
