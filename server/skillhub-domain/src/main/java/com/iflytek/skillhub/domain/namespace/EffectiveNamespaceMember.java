package com.iflytek.skillhub.domain.namespace;

/**
 * One user who can act in a Namespace through manual membership, an active source-owned grant, or
 * both, with the highest of the two roles (REQ-DEP-01, REQ-DEP-09).
 *
 * <p>Profile fields travel with the row so a recipient list does not need a second lookup and can
 * page over the union in the database.
 */
public record EffectiveNamespaceMember(
        String userId,
        String displayName,
        String avatarUrl,
        NamespaceRole role
) {
}
