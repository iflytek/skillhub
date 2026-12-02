package com.iflytek.skillhub.dto.ownership;

/**
 * What removing one member takes away (REQ-DEP-06).
 *
 * <p>Shown before the operator confirms: how many Skills become namespace-owned, how many
 * maintainer assignments are cleared, and that internal access ends as soon as the removal
 * commits. Public content stays public.
 */
public record MemberRemovalImpactResponse(
        String userId,
        long ownedSkills,
        long maintainedSkills,
        boolean losesInternalAccessImmediately) {
}
