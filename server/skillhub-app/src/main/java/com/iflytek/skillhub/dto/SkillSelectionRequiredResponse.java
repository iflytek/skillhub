package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.domain.skill.service.SkillSelectionRequiredException;

import java.util.List;

/**
 * Error data for {@code error.skill.selectionRequired}: the records the caller may select (REQ-ADDR-08).
 */
public record SkillSelectionRequiredResponse(String slug, List<Candidate> candidates) {

    public record Candidate(Long skillId, String displayName, String visibility) {
    }

    public static SkillSelectionRequiredResponse from(SkillSelectionRequiredException error) {
        return new SkillSelectionRequiredResponse(error.slug(), error.candidates().stream()
                .map(candidate -> new Candidate(candidate.skillId(), candidate.displayName(),
                        candidate.visibility() == null ? null : candidate.visibility().name()))
                .toList());
    }
}
