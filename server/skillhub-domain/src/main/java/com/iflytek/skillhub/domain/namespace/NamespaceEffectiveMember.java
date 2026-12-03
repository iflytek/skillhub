package com.iflytek.skillhub.domain.namespace;

/**
 * One active namespace participant with the highest role from manual membership and source grants.
 */
public record NamespaceEffectiveMember(String userId, NamespaceRole role) {
}
