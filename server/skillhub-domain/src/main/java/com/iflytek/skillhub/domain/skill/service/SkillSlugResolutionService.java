package com.iflytek.skillhub.domain.skill.service;

import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Resolves ambiguous namespace-slug pairs to the most appropriate skill record for the caller.
 *
 * <p>Slug-only calls keep the established rule. An explicit {@code skillId} selects that exact record
 * and never falls back to the slug. When the established rule cannot single out a record the caller
 * could use, the request fails with a selection-required conflict instead of guessing.
 */
@Service
public class SkillSlugResolutionService {

    public enum Preference {
        CURRENT_USER,
        PUBLISHED
    }

    private final SkillRepository skillRepository;

    public SkillSlugResolutionService(SkillRepository skillRepository) {
        this.skillRepository = skillRepository;
    }

    public Skill resolve(Long namespaceId, String slug, String currentUserId, Preference preference) {
        return resolve(namespaceId, slug, null, currentUserId, preference);
    }

    public Skill resolve(Long namespaceId,
                         String slug,
                         Long skillId,
                         String currentUserId,
                         Preference preference) {
        List<Skill> skills = skillRepository.findByNamespaceIdAndSlug(namespaceId, slug);
        if (skillId != null) {
            // An ID selects one record and nothing else: an ID from another namespace or slug, or a
            // record that no longer carries this path, is treated exactly like an unknown ID.
            return skills.stream()
                    .filter(skill -> skillId.equals(skill.getId()))
                    .findFirst()
                    .orElseThrow(() -> new DomainNotFoundException("error.skill.notFound", slug));
        }
        if (skills.isEmpty()) {
            throw new DomainBadRequestException("error.skill.notFound", slug);
        }

        Optional<Skill> ownSkill = currentUserId == null
                ? Optional.empty()
                : skills.stream().filter(skill -> currentUserId.equals(skill.getOwnerId())).findFirst();
        List<Skill> publishedSkills = skills.stream()
                .filter(skill -> skill.getLatestVersionId() != null && !skill.isHidden())
                .toList();

        List<Skill> candidates = preference == Preference.CURRENT_USER
                ? ownSkill.map(List::of).orElse(publishedSkills)
                : publishedSkills.isEmpty() ? ownSkill.map(List::of).orElseGet(List::of) : publishedSkills;

        if (candidates.size() > 1) {
            List<Skill> readable = candidates.stream()
                    .filter(skill -> skill.getVisibility() == SkillVisibility.PUBLIC
                            || (currentUserId != null && currentUserId.equals(skill.getOwnerId())))
                    .toList();
            if (readable.size() == 1) {
                return readable.get(0);
            }
            if (readable.isEmpty()) {
                throw new DomainBadRequestException("error.skill.notFound", slug);
            }
            throw new DomainConflictException(
                    "error.skill.selectionRequired",
                    slug,
                    readable.stream().map(skill -> String.valueOf(skill.getId())).collect(Collectors.joining(", ")));
        }
        if (candidates.isEmpty()) {
            throw new DomainBadRequestException("error.skill.notFound", slug);
        }
        return candidates.get(0);
    }
}
