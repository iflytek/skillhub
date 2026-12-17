package com.iflytek.skillhub.githubsync;

import java.util.Optional;

public interface GithubSourceRepository {
    Optional<GithubSourceBinding> findByNamespaceIdAndRepositoryId(Long namespaceId, Long repositoryId);
    Optional<GithubSourceBinding> findById(Long id);
    /** Pessimistically locks one source row so grant changes serialize with automatic approval. */
    Optional<GithubSourceBinding> findLockedById(Long id);
    GithubSourceBinding save(GithubSourceBinding source);
}
