package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversion;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionItem;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.List;

/**
 * Query-side reads for the namespace ownership screens (REQ-DEP-05, REQ-DEP-06).
 *
 * <p>These are presentation projections, so they live here rather than in the domain repositories:
 * the remediation list joins Skills to membership state, and the progress view groups conversion
 * items by event.
 */
public interface SkillOwnershipQueryRepository {

    /**
     * User-owned Skills in one namespace whose owner is no longer an active member. This is the
     * historical remediation list: upgrading never converts these, an operator decides.
     */
    Page<Skill> findDepartedOwnedSkills(Long namespaceId, String keyword, Pageable pageable);

    /** Namespace-owned Skills in one namespace with no maintainer. */
    Page<Skill> findSkillsWithoutMaintainer(Long namespaceId, String keyword, Pageable pageable);

    /** Items of one removal event, for the progress view. */
    List<SkillOwnershipConversionItem> findConversionItems(Long conversionId);

    /** User-owned Skills the member owns in the namespace, for the removal impact dialog. */
    long countOwnedSkills(Long namespaceId, String userId);

    /** Namespace-owned Skills the member maintains in the namespace. */
    long countMaintainedSkills(Long namespaceId, String userId);

    /** Unfinished removal events in one namespace, newest first. */
    List<SkillOwnershipConversion> findUnfinishedConversions(Long namespaceId, int limit);
}
