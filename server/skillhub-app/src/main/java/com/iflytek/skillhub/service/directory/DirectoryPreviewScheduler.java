package com.iflytek.skillhub.service.directory;

import com.iflytek.skillhub.config.DirectoryPullProperties;
import com.iflytek.skillhub.domain.organization.DirectoryReconciliationRepository;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** A scheduled worker may publish previews, never approvals. Claim each source in its own transaction. */
@Component
class DirectoryPreviewScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(DirectoryPreviewScheduler.class);
    private final DirectoryPullProperties properties;
    private final DirectoryReconciliationRepository repository;
    private final FeishuDirectoryReconciliationService service;
    private final Semaphore capacity = new Semaphore(4);

    DirectoryPreviewScheduler(DirectoryPullProperties properties, DirectoryReconciliationRepository repository,
                              FeishuDirectoryReconciliationService service) {
        this.properties = properties;
        this.repository = repository;
        this.service = service;
    }

    @Scheduled(fixedDelay = 30, timeUnit = TimeUnit.SECONDS)
    void poll() {
        if (!properties.isSchedulingEnabled()) {
            return;
        }
        for (var scope : repository.due()) {
            if (!capacity.tryAcquire()) {
                return;
            }
            Thread.startVirtualThread(() -> {
                try {
                    service.scheduledPreview(scope);
                } catch (DomainConflictException changed) {
                    LOG.debug("Directory preview invalidated by a concurrent change");
                } catch (DataAccessException unavailable) {
                    LOG.warn("Directory preview could not be persisted ({})", unavailable.getClass().getSimpleName());
                } finally {
                    capacity.release();
                }
            });
        }
    }
}
