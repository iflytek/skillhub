package com.iflytek.skillhub.repository;

import com.iflytek.skillhub.domain.namespace.NamespaceMember;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillOwnershipType;
import com.iflytek.skillhub.domain.skill.conversion.SkillConversionEventStatus;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversion;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionItem;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;


/**
 * Executes the namespace ownership screens' queries (REQ-DEP-05, REQ-DEP-06).
 *
 * <p>These are presentation projections over Skills and conversion rows, so they stay out of the
 * domain repositories.
 */
@Repository
public class JpaSkillOwnershipQueryRepository implements SkillOwnershipQueryRepository {

    private final EntityManager entityManager;

    public JpaSkillOwnershipQueryRepository(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public Page<Skill> findDepartedOwnedSkills(Long namespaceId, String keyword, Pageable pageable) {
        return searchSkills((builder, query, root) -> departedPredicates(builder, query, root, namespaceId, keyword),
                pageable);
    }

    @Override
    public Page<Skill> findSkillsWithoutMaintainer(Long namespaceId, String keyword, Pageable pageable) {
        return searchSkills((builder, query, root) -> withoutMaintainerPredicates(builder, root, namespaceId, keyword),
                pageable);
    }

    /** Builds the predicates for one root; the query is needed for the membership subquery. */
    @FunctionalInterface
    private interface PredicateFactory {
        Predicate[] build(CriteriaBuilder builder, CriteriaQuery<?> query, Root<Skill> root);
    }

    @Override
    public List<SkillOwnershipConversionItem> findConversionItems(Long conversionId) {
        return entityManager.createQuery(
                        "select i from SkillOwnershipConversionItem i "
                                + "where i.conversionId = :conversionId order by i.id asc",
                        SkillOwnershipConversionItem.class)
                .setParameter("conversionId", conversionId)
                .getResultList();
    }

    @Override
    public long countOwnedSkills(Long namespaceId, String userId) {
        return entityManager.createQuery(
                        "select count(s) from Skill s where s.namespaceId = :namespaceId "
                                + "and s.ownershipType = :type and s.ownerId = :userId and s.sourceSkillId is null",
                        Long.class)
                .setParameter("namespaceId", namespaceId)
                .setParameter("type", SkillOwnershipType.USER)
                .setParameter("userId", userId)
                .getSingleResult();
    }

    @Override
    public long countMaintainedSkills(Long namespaceId, String userId) {
        return entityManager.createQuery(
                        "select count(s) from Skill s where s.namespaceId = :namespaceId "
                                + "and s.ownershipType = :type and s.maintainerId = :userId and s.sourceSkillId is null",
                        Long.class)
                .setParameter("namespaceId", namespaceId)
                .setParameter("type", SkillOwnershipType.NAMESPACE)
                .setParameter("userId", userId)
                .getSingleResult();
    }

    @Override
    public List<SkillOwnershipConversion> findUnfinishedConversions(Long namespaceId, int limit) {
        return entityManager.createQuery(
                        "select c from SkillOwnershipConversion c "
                                + "where c.namespaceId = :namespaceId and c.status = :status order by c.id desc",
                        SkillOwnershipConversion.class)
                .setParameter("namespaceId", namespaceId)
                .setParameter("status", SkillConversionEventStatus.PENDING)
                .setMaxResults(limit)
                .getResultList();
    }

    /** Page and total share one predicate factory, so the two can never disagree. */
    private Page<Skill> searchSkills(PredicateFactory predicates, Pageable pageable) {
        CriteriaBuilder builder = entityManager.getCriteriaBuilder();

        CriteriaQuery<Skill> query = builder.createQuery(Skill.class);
        Root<Skill> root = query.from(Skill.class);
        query.select(root)
                .where(predicates.build(builder, query, root))
                .orderBy(builder.desc(root.get("updatedAt")));
        TypedQuery<Skill> typedQuery = entityManager.createQuery(query);
        typedQuery.setFirstResult((int) pageable.getOffset());
        typedQuery.setMaxResults(pageable.getPageSize());

        CriteriaQuery<Long> countQuery = builder.createQuery(Long.class);
        Root<Skill> countRoot = countQuery.from(Skill.class);
        countQuery.select(builder.count(countRoot)).where(predicates.build(builder, countQuery, countRoot));

        return new PageImpl<>(typedQuery.getResultList(), pageable,
                entityManager.createQuery(countQuery).getSingleResult());
    }

    private Predicate[] departedPredicates(CriteriaBuilder builder,
                                           CriteriaQuery<?> query,
                                           Root<Skill> root,
                                           Long namespaceId,
                                           String keyword) {
        List<Predicate> predicates = new ArrayList<>();
        predicates.add(builder.equal(root.get("namespaceId"), namespaceId));
        predicates.add(builder.equal(root.get("ownershipType"), SkillOwnershipType.USER));
        predicates.add(builder.isNull(root.get("sourceSkillId")));

        // The owner is no longer a member of this namespace (REQ-DEP-05).
        Subquery<Long> membership = query.subquery(Long.class);
        Root<NamespaceMember> member = membership.from(NamespaceMember.class);
        membership.select(member.get("id")).where(
                builder.equal(member.get("namespaceId"), root.get("namespaceId")),
                builder.equal(member.get("userId"), root.get("ownerId")));
        predicates.add(builder.not(builder.exists(membership)));

        addKeyword(builder, root, keyword, predicates);
        return predicates.toArray(Predicate[]::new);
    }

    private Predicate[] withoutMaintainerPredicates(CriteriaBuilder builder,
                                                    Root<Skill> root,
                                                    Long namespaceId,
                                                    String keyword) {
        List<Predicate> predicates = new ArrayList<>();
        predicates.add(builder.equal(root.get("namespaceId"), namespaceId));
        predicates.add(builder.equal(root.get("ownershipType"), SkillOwnershipType.NAMESPACE));
        predicates.add(builder.isNull(root.get("maintainerId")));
        predicates.add(builder.isNull(root.get("sourceSkillId")));
        addKeyword(builder, root, keyword, predicates);
        return predicates.toArray(Predicate[]::new);
    }

    private void addKeyword(CriteriaBuilder builder, Root<Skill> root, String keyword, List<Predicate> predicates) {
        if (!StringUtils.hasText(keyword)) {
            return;
        }
        String pattern = "%" + keyword.trim().toLowerCase(Locale.ROOT) + "%";
        predicates.add(builder.or(
                builder.like(builder.lower(root.get("slug")), pattern),
                builder.like(builder.lower(root.get("displayName")), pattern)));
    }
}
