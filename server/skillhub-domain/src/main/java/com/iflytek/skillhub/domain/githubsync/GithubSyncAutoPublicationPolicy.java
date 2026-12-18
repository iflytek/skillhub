package com.iflytek.skillhub.domain.githubsync;

import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillStatus;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import java.util.UUID;

/**
 * Scope rules shared by the per-binding GitHub sync auto-publication grant.
 *
 * <p>The domain module cannot depend on {@code skillhub-github-sync}, so the grant identity is a
 * plain port. The concrete service in {@code skillhub-app} resolves the source binding and returns
 * its current grant for a sync submission. First publications, visibility changes, non-managed or
 * hidden Skills are never eligible; the license-fingerprint gate is enforced later, at scan
 * completion, by the application-side auto-publication engine.
 */
public interface GithubSyncAutoPublicationPolicy {

    /**
     * The grant to capture for an eligible sync submission, or {@code null} when the source is not
     * trusted or the submission is not a routine content update.
     */
    default UUID grantForSubmission(Long sourceId, Skill skill, boolean newSkill,
                                    SkillVisibility targetVisibility) {
        return null;
    }

    /**
     * Whether a submission is the routine case trust may cover: an update of an existing, active,
     * non-hidden, GitHub-managed Skill whose target visibility does not change.
     */
    default boolean isEligibleUpdate(Skill skill, boolean newSkill, SkillVisibility targetVisibility) {
        return !newSkill
                && skill != null
                && skill.isGithubSyncManaged()
                && skill.getStatus() == SkillStatus.ACTIVE
                && !skill.isHidden()
                && skill.getLatestVersionId() != null
                && skill.getVisibility() == targetVisibility;
    }
}
