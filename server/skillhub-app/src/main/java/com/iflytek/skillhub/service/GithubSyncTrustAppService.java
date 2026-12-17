package com.iflytek.skillhub.service;

import com.iflytek.skillhub.domain.audit.AuditDetail;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.review.ReviewAutoPublicationHandoff;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.GithubSyncTrustResponse;
import com.iflytek.skillhub.githubsync.GithubSourceBinding;
import com.iflytek.skillhub.githubsync.GithubSourceRepository;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.GithubSyncManagementQueryRepository;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Grants, mutates and revokes per-repository auto-publication trust for the platform {@code @github}
 * source. Only {@code CATALOG} ({@code @github}) sources are in scope; every other namespace is
 * rejected as not found. Revocation hands all in-flight work captured under the previous grant back
 * to normal review. Re-granting an already trusted source keeps its grant identity so its in-flight
 * tasks stay traceable, while a revocation followed by a fresh grant issues a new identity that can
 * never revive the old tasks.
 */
@Service
public class GithubSyncTrustAppService {
    private final GithubSourceRepository sources;
    private final GithubSyncManagementQueryRepository management;
    private final ReviewAutoPublicationHandoff handoff;
    private final AuditLogService audits;
    private final RequestIdAccessor requestIds;

    public GithubSyncTrustAppService(GithubSourceRepository sources,
                                     GithubSyncManagementQueryRepository management,
                                     ReviewAutoPublicationHandoff handoff,
                                     AuditLogService audits,
                                     RequestIdAccessor requestIds) {
        this.sources = sources;
        this.management = management;
        this.handoff = handoff;
        this.audits = audits;
        this.requestIds = requestIds;
    }

    public GithubSyncTrustResponse get(long sourceId) {
        return response(sourceId, source(sourceId));
    }

    @Transactional
    public GithubSyncTrustResponse update(long sourceId, boolean granted, String reason,
                                          String actorId, AuditRequestContext context) {
        GithubSourceBinding binding = sources.findLockedById(sourceId)
                .filter(candidate -> candidate.getNamespaceId().equals(management.platformNamespaceId()))
                .orElseThrow(() -> new DomainNotFoundException("error.githubSync.source.notFound"));
        UUID before = binding.getAutoPublishTrustGrantId();
        if (granted) {
            String trimmed = reason == null ? null : reason.trim();
            if (trimmed == null || trimmed.isEmpty() || trimmed.length() > 2000) {
                throw new DomainBadRequestException("error.githubSync.trust.reason");
            }
            if (before != null) {
                binding.updateAutoPublicationTrust(actorId, trimmed, Instant.now());
            } else {
                binding.grantAutoPublication(actorId, trimmed, Instant.now());
            }
        } else if (before == null) {
            return response(sourceId, binding);
        } else {
            binding.revokeAutoPublication();
        }
        UUID after = binding.getAutoPublishTrustGrantId();
        GithubSourceBinding saved = sources.save(binding);
        int handedOff = granted ? 0 : handoff.handOffSource(before);
        audits.record(actorId,
                granted ? "GITHUB_SYNC_TRUST_GRANT" : "GITHUB_SYNC_TRUST_REVOKE",
                "GITHUB_SOURCE", sourceId,
                requestIds.current(), context.clientIp(), context.userAgent(),
                AuditDetail.builder()
                        .put("namespaceId", binding.getNamespaceId())
                        .put("repositoryId", saved.getRepositoryId())
                        .put("beforeGrantId", before == null ? null : before.toString())
                        .put("afterGrantId", after == null ? null : after.toString())
                        .put("reason", granted ? saved.getAutoPublishTrustReason() : null)
                        .put("handedOffTasks", handedOff)
                        .build());
        return response(sourceId, saved);
    }

    private GithubSourceBinding source(long sourceId) {
        return sources.findById(sourceId)
                .filter(candidate -> candidate.getNamespaceId().equals(management.platformNamespaceId()))
                .orElseThrow(() -> new DomainNotFoundException("error.githubSync.source.notFound"));
    }

    private GithubSyncTrustResponse response(long sourceId, GithubSourceBinding binding) {
        boolean trusted = binding.isAutoPublicationTrusted();
        return new GithubSyncTrustResponse(sourceId, trusted, binding.getAutoPublishTrustGrantId(),
                binding.getAutoPublishTrustedBy(), binding.getAutoPublishTrustedAt(),
                binding.getAutoPublishTrustReason(), binding.getAutoPublishTrustPolicyJson());
    }
}
