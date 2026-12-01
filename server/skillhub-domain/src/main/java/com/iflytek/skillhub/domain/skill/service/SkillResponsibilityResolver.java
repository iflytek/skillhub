package com.iflytek.skillhub.domain.skill.service;

import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceType;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.conversion.SkillOwnershipConversionService;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves who is responsible for a Skill (REQ-OM-04, REQ-OM-05).
 *
 * <p>The responsible user is the owner of a user-owned Skill, or the maintainer of a
 * namespace-owned Skill. A linked global copy takes responsibility from its source through
 * {@code source_skill_id} and never keeps an independent relationship. Namespace ownership itself
 * grants no individual responsibility.
 *
 * <p>Two views are offered on purpose: {@link #responsibleUser} applies the membership rule for
 * authorization, while {@link #recordedResponsibleUser} keeps the stored relationship for display
 * and attribution, so a maintainer who left is still shown but loses management rights.
 */
@Service
public class SkillResponsibilityResolver {

    /** Copies are expected to form a chain of one; the bound only makes a bad chain terminate. */
    private static final int MAX_SOURCE_HOPS = 8;

    private final SkillRepository skillRepository;
    private final NamespaceRepository namespaceRepository;
    private final NamespaceMemberRepository namespaceMemberRepository;
    private final SkillOwnershipConversionService conversionService;

    public SkillResponsibilityResolver(SkillRepository skillRepository,
                                       NamespaceRepository namespaceRepository,
                                       NamespaceMemberRepository namespaceMemberRepository,
                                       SkillOwnershipConversionService conversionService) {
        this.skillRepository = skillRepository;
        this.namespaceRepository = namespaceRepository;
        this.namespaceMemberRepository = namespaceMemberRepository;
        this.conversionService = conversionService;
    }

    /** Whether {@code userId} is the responsible user and still allowed to act (REQ-OM-04). */
    public boolean isResponsible(Skill skill, String userId) {
        return userId != null && responsibleUser(skill).filter(userId::equals).isPresent();
    }

    /**
     * Effective responsible user, after following the copy-to-source association and applying the
     * membership rule for TEAM namespaces.
     */
    public Optional<String> responsibleUser(Skill skill) {
        Skill effective = effectiveSkill(skill);
        Optional<String> recorded = recordedResponsibleUser(effective);
        if (recorded.isEmpty() || !requiresMembership(effective)) {
            return recorded;
        }
        return recorded.filter(userId -> namespaceMemberRepository
                        .findByNamespaceIdAndUserId(effective.getNamespaceId(), userId)
                        .isPresent())
                // REQ-DEP-09: a recorded removal restricts the responsibility it took away until
                // that responsibility changes, so a rejoin alone does not restore it.
                .filter(userId -> !conversionService.isRestricted(effective, userId));
    }

    /**
     * Stored responsible user, after following the copy-to-source association: the owner for a
     * user-owned Skill, the maintainer for a namespace-owned one, empty when it has none.
     */
    public Optional<String> recordedResponsibleUser(Skill skill) {
        Skill effective = effectiveSkill(skill);
        return effective.isNamespaceOwned()
                ? Optional.ofNullable(effective.getMaintainerId())
                : Optional.ofNullable(effective.getOwnerId());
    }

    /** The Skill that actually carries the relationship: a copy defers to its source. */
    public Skill effectiveSkill(Skill skill) {
        Skill current = skill;
        Set<Long> seen = new HashSet<>();
        for (int hop = 0; hop < MAX_SOURCE_HOPS && current.getSourceSkillId() != null; hop++) {
            if (current.getId() != null && !seen.add(current.getId())) {
                break;
            }
            Optional<Skill> source = skillRepository.findById(current.getSourceSkillId());
            if (source.isEmpty()) {
                break;
            }
            current = source.get();
        }
        return current;
    }

    private boolean requiresMembership(Skill skill) {
        return namespaceRepository.findById(skill.getNamespaceId())
                .map(Namespace::getType)
                .map(type -> type == NamespaceType.TEAM)
                .orElse(false);
    }
}
