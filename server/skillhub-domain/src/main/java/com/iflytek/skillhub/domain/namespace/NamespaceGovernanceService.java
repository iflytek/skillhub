package com.iflytek.skillhub.domain.namespace;

import com.iflytek.skillhub.domain.audit.AuditDetail;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Applies namespace lifecycle transitions such as freeze, unfreeze, archive,
 * and restore while recording audit history.
 */
@Service
public class NamespaceGovernanceService {

    private final NamespaceRepository namespaceRepository;
    private final NamespaceMemberRepository namespaceMemberRepository;
    private final NamespaceAccessService namespaceAccessService;
    private final NamespaceAccessPolicy namespaceAccessPolicy;
    private final AuditLogService auditLogService;
    private final UserAccountRepository userAccountRepository;

    public NamespaceGovernanceService(NamespaceRepository namespaceRepository,
                                      NamespaceMemberRepository namespaceMemberRepository,
                                      NamespaceAccessService namespaceAccessService,
                                      NamespaceAccessPolicy namespaceAccessPolicy,
                                      AuditLogService auditLogService,
                                      UserAccountRepository userAccountRepository) {
        this.namespaceRepository = namespaceRepository;
        this.namespaceMemberRepository = namespaceMemberRepository;
        this.namespaceAccessService = namespaceAccessService;
        this.namespaceAccessPolicy = namespaceAccessPolicy;
        this.auditLogService = auditLogService;
        this.userAccountRepository = userAccountRepository;
    }

    @Transactional
    public Namespace freezeNamespace(String slug,
                                     String actorUserId,
                                     String reason,
                                     String requestId,
                                     String clientIp,
                                     String userAgent) {
        userAccountRepository.findLockedById(actorUserId);
        Namespace namespace = loadNamespaceBySlug(slug);
        NamespaceRole role = requireRole(namespace.getId(), actorUserId);
        if (namespace.getStatus() != NamespaceStatus.ACTIVE) {
            throw new DomainBadRequestException("error.namespace.state.transition.invalid", namespace.getSlug());
        }
        if (!namespaceAccessPolicy.canFreeze(namespace, role)) {
            throw new DomainForbiddenException("error.namespace.lifecycle.forbidden", namespace.getSlug());
        }
        namespace.setStatus(NamespaceStatus.FROZEN);
        Namespace updated = namespaceRepository.save(namespace);
        record("FREEZE_NAMESPACE", actorUserId, updated.getId(), requestId, clientIp, userAgent, reason);
        return updated;
    }

    @Transactional
    public Namespace freezeNamespaceByPlatformAdmin(String slug,
                                                    String actorUserId,
                                                    String reason,
                                                    String requestId,
                                                    String clientIp,
                                                    String userAgent) {
        userAccountRepository.findLockedById(actorUserId);
        Namespace namespace = loadNamespaceBySlug(slug);
        if (namespace.getStatus() != NamespaceStatus.ACTIVE) {
            throw new DomainBadRequestException("error.namespace.state.transition.invalid", namespace.getSlug());
        }
        namespace.setStatus(NamespaceStatus.FROZEN);
        Namespace updated = namespaceRepository.save(namespace);
        record("FREEZE_NAMESPACE", actorUserId, updated.getId(), requestId, clientIp, userAgent, reason);
        return updated;
    }

    @Transactional
    public Namespace unfreezeNamespace(String slug,
                                       String actorUserId,
                                       String requestId,
                                       String clientIp,
                                       String userAgent) {
        userAccountRepository.findLockedById(actorUserId);
        Namespace namespace = loadNamespaceBySlug(slug);
        NamespaceRole role = requireRole(namespace.getId(), actorUserId);
        if (namespace.getStatus() != NamespaceStatus.FROZEN) {
            throw new DomainBadRequestException("error.namespace.state.transition.invalid", namespace.getSlug());
        }
        if (!namespaceAccessPolicy.canUnfreeze(namespace, role)) {
            throw new DomainForbiddenException("error.namespace.lifecycle.forbidden", namespace.getSlug());
        }
        namespace.setStatus(NamespaceStatus.ACTIVE);
        Namespace updated = namespaceRepository.save(namespace);
        record("UNFREEZE_NAMESPACE", actorUserId, updated.getId(), requestId, clientIp, userAgent, null);
        return updated;
    }

    @Transactional
    public Namespace unfreezeNamespaceByPlatformAdmin(String slug,
                                                      String actorUserId,
                                                      String requestId,
                                                      String clientIp,
                                                      String userAgent) {
        userAccountRepository.findLockedById(actorUserId);
        Namespace namespace = loadNamespaceBySlug(slug);
        if (namespace.getStatus() != NamespaceStatus.FROZEN) {
            throw new DomainBadRequestException("error.namespace.state.transition.invalid", namespace.getSlug());
        }
        namespace.setStatus(NamespaceStatus.ACTIVE);
        Namespace updated = namespaceRepository.save(namespace);
        record("UNFREEZE_NAMESPACE", actorUserId, updated.getId(), requestId, clientIp, userAgent, null);
        return updated;
    }

    @Transactional
    public Namespace archiveNamespace(String slug,
                                      String actorUserId,
                                      String reason,
                                      String requestId,
                                      String clientIp,
                                      String userAgent) {
        userAccountRepository.findLockedById(actorUserId);
        Namespace namespace = loadNamespaceBySlug(slug);
        NamespaceRole role = requireRole(namespace.getId(), actorUserId);
        if (namespace.getStatus() == NamespaceStatus.ARCHIVED) {
            throw new DomainBadRequestException("error.namespace.state.transition.invalid", namespace.getSlug());
        }
        if (!namespaceAccessPolicy.canArchive(namespace, role)) {
            throw new DomainForbiddenException("error.namespace.lifecycle.forbidden", namespace.getSlug());
        }
        namespace.setStatus(NamespaceStatus.ARCHIVED);
        Namespace updated = namespaceRepository.save(namespace);
        record("ARCHIVE_NAMESPACE", actorUserId, updated.getId(), requestId, clientIp, userAgent, reason);
        return updated;
    }

    @Transactional
    public Namespace archiveNamespaceByPlatformAdmin(String slug,
                                                     String actorUserId,
                                                     String reason,
                                                     String requestId,
                                                     String clientIp,
                                                     String userAgent) {
        userAccountRepository.findLockedById(actorUserId);
        Namespace namespace = loadNamespaceBySlug(slug);
        if (namespace.getStatus() == NamespaceStatus.ARCHIVED) {
            throw new DomainBadRequestException("error.namespace.state.transition.invalid", namespace.getSlug());
        }
        namespace.setStatus(NamespaceStatus.ARCHIVED);
        Namespace updated = namespaceRepository.save(namespace);
        record("ARCHIVE_NAMESPACE", actorUserId, updated.getId(), requestId, clientIp, userAgent, reason);
        return updated;
    }

    @Transactional
    public Namespace restoreNamespace(String slug,
                                      String actorUserId,
                                      String requestId,
                                      String clientIp,
                                      String userAgent) {
        userAccountRepository.findLockedById(actorUserId);
        Namespace namespace = loadNamespaceBySlug(slug);
        NamespaceRole role = requireRole(namespace.getId(), actorUserId);
        if (namespace.getStatus() != NamespaceStatus.ARCHIVED) {
            throw new DomainBadRequestException("error.namespace.state.transition.invalid", namespace.getSlug());
        }
        if (!namespaceAccessPolicy.canRestore(namespace, role)) {
            throw new DomainForbiddenException("error.namespace.lifecycle.forbidden", namespace.getSlug());
        }
        namespace.setStatus(NamespaceStatus.ACTIVE);
        Namespace updated = namespaceRepository.save(namespace);
        record("RESTORE_NAMESPACE", actorUserId, updated.getId(), requestId, clientIp, userAgent, null);
        return updated;
    }

    @Transactional
    public Namespace restoreNamespaceByPlatformAdmin(String slug,
                                                     String actorUserId,
                                                     String requestId,
                                                     String clientIp,
                                                     String userAgent) {
        userAccountRepository.findLockedById(actorUserId);
        Namespace namespace = loadNamespaceBySlug(slug);
        if (namespace.getStatus() != NamespaceStatus.ARCHIVED) {
            throw new DomainBadRequestException("error.namespace.state.transition.invalid", namespace.getSlug());
        }
        namespace.setStatus(NamespaceStatus.ACTIVE);
        Namespace updated = namespaceRepository.save(namespace);
        record("RESTORE_NAMESPACE", actorUserId, updated.getId(), requestId, clientIp, userAgent, null);
        return updated;
    }

    private Namespace loadNamespaceBySlug(String slug) {
        Long namespaceId = namespaceRepository.findIdBySlug(slug)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.slug.notFound", slug));
        Namespace namespace = namespaceRepository.findLockedById(namespaceId)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.slug.notFound", slug));
        if (namespaceAccessPolicy.isImmutable(namespace)) {
            throw new DomainBadRequestException("error.namespace.system.immutable", slug);
        }
        return namespace;
    }

    private NamespaceRole requireRole(Long namespaceId, String userId) {
        return namespaceAccessService.findRole(namespaceId, userId)
                .orElseThrow(() -> new DomainForbiddenException("error.namespace.membership.required"));
    }

    private void record(String action,
                        String actorUserId,
                        Long namespaceId,
                        String requestId,
                        String clientIp,
                        String userAgent,
                        String reason) {
        auditLogService.record(
                actorUserId,
                action,
                "NAMESPACE",
                namespaceId,
                requestId,
                clientIp,
                userAgent,
                reason == null || reason.isBlank() ? null : AuditDetail.of("reason", reason)
        );
    }
}
