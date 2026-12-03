package com.iflytek.skillhub.domain.skill;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;

/**
 * Domain repository contract for loading and persisting skill aggregates and common read models.
 */
public interface SkillRepository {
    Optional<Skill> findById(Long id);
    Optional<Skill> findLockedById(Long id);
    List<Skill> findByIdIn(List<Long> ids);
    List<Skill> findAll();
    List<Skill> findByNamespaceIdAndSlug(Long namespaceId, String slug);
    List<Skill> findByNamespaceIdInAndSlugIn(List<Long> namespaceIds, List<String> slugs);
    Optional<Skill> findByNamespaceIdAndSlugAndOwnerId(Long namespaceId, String slug, String ownerId);
    List<Skill> findByNamespaceIdAndStatus(Long namespaceId, SkillStatus status);
    boolean existsByNamespaceId(Long namespaceId);
    Skill save(Skill skill);
    void flush();
    void delete(Skill skill);
    List<Skill> findByOwnerId(String ownerId);
    List<Skill> findByMaintainerId(String maintainerId);
    void incrementDownloadCount(Long skillId);
    void incrementSubscriptionCount(Long skillId);
    void decrementSubscriptionCount(Long skillId);
    /** Active global copies whose source is one of the given Skills. */
    List<Skill> findBySourceSkillIdIn(List<Long> sourceSkillIds);

    List<Skill> findBySlug(String slug);
    List<Skill> findByNamespaceSlugAndSlug(String namespaceSlug, String slug);
}
