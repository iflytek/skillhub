package com.iflytek.skillhub.domain.skill.service;

import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillVisibility;

import java.util.List;
import java.util.stream.Collectors;

/**
 * A slug matched several records and no established rule picks one (REQ-ADDR-05, REQ-ADDR-08).
 *
 * <p>The message stays {@code error.skill.selectionRequired}; the candidates are also carried as data so
 * a client can offer a selection. Callers pass only records the requester may use for the operation.
 */
public class SkillSelectionRequiredException extends DomainConflictException {

    public static final String MESSAGE_CODE = "error.skill.selectionRequired";

    private final String slug;
    private final List<Candidate> candidates;

    public SkillSelectionRequiredException(String slug, List<Skill> candidates) {
        super(MESSAGE_CODE, slug, candidates.stream()
                .map(skill -> String.valueOf(skill.getId()))
                .collect(Collectors.joining(", ")));
        this.slug = slug;
        this.candidates = candidates.stream()
                .map(skill -> new Candidate(skill.getId(), skill.getDisplayName(), skill.getVisibility()))
                .toList();
    }

    public String slug() {
        return slug;
    }

    public List<Candidate> candidates() {
        return candidates;
    }

    /** One record the requester may select. */
    public record Candidate(Long skillId, String displayName, SkillVisibility visibility) {
    }
}
