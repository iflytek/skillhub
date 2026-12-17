package com.iflytek.skillhub.githubsync;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GithubSourceRepository {
    Optional<GithubSourceBinding> findByNamespaceIdAndRepositoryId(Long namespaceId, Long repositoryId);
    Optional<GithubSourceBinding> findById(Long id);
    /** Pessimistically locks one source row so grant changes serialize with automatic approval. */
    Optional<GithubSourceBinding> findLockedById(Long id);
    GithubSourceBinding save(GithubSourceBinding source);
    /** Sources holding one trust grant, used by revocation to hand off their in-flight work. */
    List<GithubSourceBinding> findByAutoPublishTrustGrantId(UUID grantId);
}
