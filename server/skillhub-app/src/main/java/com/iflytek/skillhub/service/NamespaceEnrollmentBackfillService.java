package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.service.NamespaceEnrollmentPolicyService.badRequest;
import static com.iflytek.skillhub.service.NamespaceEnrollmentPolicyService.conflict;
import static com.iflytek.skillhub.service.NamespaceEnrollmentPolicyService.notFound;
import static com.iflytek.skillhub.service.NamespaceEnrollmentPolicyService.requireActive;
import static com.iflytek.skillhub.service.NamespaceEnrollmentPolicyService.requireVersion;
import static com.iflytek.skillhub.service.NamespaceEnrollmentPolicyService.validatePage;

import com.iflytek.skillhub.domain.namespace.NamespaceAccessService;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.*;
import com.iflytek.skillhub.repository.NamespaceEnrollmentBackfillRepository;
import com.iflytek.skillhub.repository.NamespaceEnrollmentBackfillRepository.Item;
import com.iflytek.skillhub.repository.NamespaceEnrollmentBackfillRepository.Preview;
import com.iflytek.skillhub.repository.NamespaceEnrollmentBackfillRepository.QueuedRun;
import com.iflytek.skillhub.repository.NamespaceEnrollmentBackfillRepository.Run;
import com.iflytek.skillhub.repository.NamespaceEnrollmentPolicyRepository;
import com.iflytek.skillhub.repository.NamespaceEnrollmentPolicyRepository.Policy;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Stores a fixed approval population and advances each approved target in its own transaction. */
@Service
public class NamespaceEnrollmentBackfillService {
    private static final Logger log = LoggerFactory.getLogger(NamespaceEnrollmentBackfillService.class);
    private static final Duration PREVIEW_TTL = Duration.ofMinutes(30);
    private static final Duration PREVIEW_RETENTION = Duration.ofHours(24);
    private static final int CLEANUP_PREVIEW_LIMIT = 16;
    private static final int CLEANUP_ITEM_LIMIT = 500;
    private static final int PREVIEW_BATCH = 200;
    private static final int EXECUTION_BATCH = 16;
    private static final int RESULT_PAGE_SIZE = 20;

    private final NamespaceEnrollmentPolicyService policies;
    private final NamespaceEnrollmentPolicyRepository policyRepository;
    private final NamespaceEnrollmentBackfillRepository repository;
    private final NamespaceEnrollmentGrantService ledger;
    private final NamespaceEnrollmentGate gate;
    private final NamespaceAccessService access;
    private final AuthMethodCatalog authentication;
    private final TransactionTemplate itemTransaction;

    public NamespaceEnrollmentBackfillService(NamespaceEnrollmentPolicyService policies,
            NamespaceEnrollmentPolicyRepository policyRepository, NamespaceEnrollmentBackfillRepository repository,
            NamespaceEnrollmentGrantService ledger, NamespaceEnrollmentGate gate, NamespaceAccessService access,
            AuthMethodCatalog authentication, PlatformTransactionManager transactions) {
        this.policies = policies;
        this.policyRepository = policyRepository;
        this.repository = repository;
        this.ledger = ledger;
        this.gate = gate;
        this.access = access;
        this.authentication = authentication;
        itemTransaction = new TransactionTemplate(transactions);
        itemTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        itemTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        itemTransaction.setTimeout(3);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, timeout = 30)
    public NamespaceEnrollmentBackfillPreviewResponse createPreview(String org, String actor, long policyId,
            NamespaceEnrollmentBackfillPreviewRequest request) {
        Policy policy = policies.requirePolicy(org, actor, policyId, false);
        requireVersion(policy, request.version());
        requireActive(policy);
        Instant epoch = policies.requireEnabled(false);
        List<String> users = normalized(request.userIds());
        if ((request.selection() == Selection.SELECTED) == users.isEmpty()) {
            throw badRequest("invalidSelection");
        }
        var targets = policyRepository.configuredTargetIds(policyId);
        policies.requireTargets(org, actor, targets, targets, false);
        boolean replacement = request.selection() == Selection.REPLACEMENT;
        var candidateTargets = replacement ? policyRepository.replacementTargetIds(policyId) : targets;
        if (replacement && candidateTargets.isEmpty()) {
            throw conflict("replacementUnavailable");
        }
        Instant now = policyRepository.now();
        var preview = new Preview(UUID.randomUUID(), policyId, policy.version(), actor, request.selection(), epoch, now,
                now.plus(PREVIEW_TTL), replacement ? policy.predecessorPolicyId() : null,
                replacement ? policy.predecessorPolicyVersion() : null);
        repository.savePreview(preview);
        if (replacement) {
            repository.snapshotReplacement(preview);
        } else {
            var sourceKeys = policy.audience() == Audience.EXTERNAL_SOURCES ? configuredExternalSources(policyId) : List.<String>of();
            repository.snapshot(policy, preview, users, sourceKeys);
        }
        for (long target : candidateTargets) {
            markExistingAccess(preview.id(), target);
        }
        return previewResponse(preview, 0, RESULT_PAGE_SIZE);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public NamespaceEnrollmentBackfillPreviewResponse getPreview(String org, String actor, long policyId, UUID id, int page, int size) {
        policies.requirePolicy(org, actor, policyId, false);
        Preview preview = requirePreview(policyId, id, actor, false);
        if (retentionElapsed(preview) && repository.runByPreview(id).isEmpty()) {
            throw notFound("previewNotFound");
        }
        policies.requireTargets(org, actor, repository.targets(id), List.of(), false);
        return previewResponse(preview, page, size);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public NamespaceEnrollmentBackfillRunResponse confirm(String org, String actor, long policyId, UUID id,
            NamespaceEnrollmentBackfillConfirmRequest request) {
        Optional<Instant> epoch = gate.lockEnabledSince();
        Policy policy = policies.requirePolicy(org, actor, policyId, true);
        Preview preview = requirePreview(policyId, id, actor, true);
        var previous = repository.runByPreview(id);
        if (previous.isEmpty() && retentionElapsed(preview)) {
            throw notFound("previewNotFound");
        }
        if (!request.confirmed()) {
            throw badRequest("confirmationRequired");
        }
        var targets = repository.targets(preview.id());
        policies.requireTargets(org, actor, targets, List.of(), false);
        if (previous.isPresent()) {
            return runResponse(previous.get(), policy, actor, epoch, 0, RESULT_PAGE_SIZE);
        }
        requireCurrent(policy, preview, epoch);
        if (!policyRepository.now().isBefore(preview.expiresAt())) {
            throw conflict("previewStale");
        }
        var configuredTargets = policyRepository.configuredTargetIds(policyId);
        policies.requireTargets(org, actor, configuredTargets, configuredTargets, false);
        var reconsidered = normalized(request.reapprovedUserIds());
        if ((!reconsidered.isEmpty() && preview.selection() != Selection.SELECTED)
                || repository.approveAgain(id, reconsidered) != reconsidered.size()) {
            throw badRequest("invalidReapproval");
        }
        if (preview.selection() == Selection.REPLACEMENT) {
            repository.revalidateReplacement(preview.id());
        }
        Run run = repository.createRun(preview);
        recordBackfill(policy, actor, preview, "BACKFILL_CONFIRMED", Map.of("previewId", id, "runId", run.id(),
                "selection", preview.selection(), "reapprovedUserIds", reconsidered));
        return runResponse(run, policy, actor, epoch, 0, RESULT_PAGE_SIZE);
    }

    @Transactional(readOnly = true)
    public NamespaceEnrollmentBackfillRunResponse getRun(String org, String actor, long policyId, long id, int page, int size) {
        Policy policy = policies.requirePolicy(org, actor, policyId, false);
        Run run = requireRun(policyId, id, false);
        policies.requireTargets(org, actor, repository.targets(run.preview().id()), List.of(), false);
        return runResponse(run, policy, actor, gate.enabledSince(), page, size);
    }

    @Transactional(readOnly = true)
    public NamespaceEnrollmentRunPageResponse listRuns(String org, String actor, long policyId, int page, int size) {
        Policy policy = policies.requirePolicy(org, actor, policyId, false);
        validatePage(page, size);
        var epoch = gate.enabledSince();
        var runs = repository.runs(policyId, actor, org == null, page, size);
        var summaries = runs.items().stream().map(row -> {
            Run run = row.run();
            return new NamespaceEnrollmentRunSummaryResponse(Long.toString(run.id()), run.preview().version(), run.status(),
                    run.createdAt(), run.updatedAt(), run.preview().actor(), retryable(run, policy, actor, epoch) && row.failedItems() > 0,
                    row.failedItems());
        }).toList();
        return new NamespaceEnrollmentRunPageResponse(summaries, runs.total());
    }

    @Transactional
    public NamespaceEnrollmentBackfillRunResponse retry(String org, String actor, long policyId, long id) {
        var epoch = gate.lockEnabledSince();
        Policy policy = policies.requirePolicy(org, actor, policyId, true);
        Run run = requireRun(policyId, id, true);
        if (!run.preview().actor().equals(actor)) {
            throw notFound("runNotFound");
        }
        requireCurrent(policy, run.preview(), epoch);
        if (run.status() != RunStatus.COMPLETED) {
            throw conflict("invalidState");
        }
        if (run.preview().selection() == Selection.REPLACEMENT) {
            policies.requireTargets(org, actor, repository.targets(run.preview().id()), List.of(), false);
        }
        int requeued = repository.retryFailures(run.preview().id());
        if (requeued == 0) {
            throw conflict("invalidState");
        }
        if (run.preview().selection() == Selection.REPLACEMENT) {
            repository.revalidateReplacement(run.preview().id());
        }
        repository.markRun(id, RunStatus.PENDING, null);
        recordBackfill(policy, actor, run.preview(), "BACKFILL_RETRIED", Map.of("runId", id, "requeuedItems", requeued));
        return runResponse(requireRun(policyId, id, false), policy, actor, epoch, 0, RESULT_PAGE_SIZE);
    }

    @Scheduled(fixedDelayString = "${skillhub.namespace.enrollment.backfill-cleanup-interval-ms:60000}",
            initialDelayString = "${skillhub.namespace.enrollment.backfill-cleanup-interval-ms:60000}")
    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = 3)
    public void cleanupExpiredPreviews() {
        if (gate.capturesFacts()) {
            repository.boundWorkTransaction();
            repository.deleteExpiredPreviews(previewRetentionCutoff(), CLEANUP_PREVIEW_LIMIT, CLEANUP_ITEM_LIMIT);
        }
    }

    @Scheduled(fixedDelayString = "${skillhub.namespace.enrollment.backfill-poll-ms:1000}")
    public void drain() {
        if (!gate.locallyEnabled()) {
            return;
        }
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        int count = 0;
        while (count < EXECUTION_BATCH && System.nanoTime() < deadline) {
            List<QueuedRun> queued = repository.queuedRuns(Math.min(4, EXECUTION_BATCH - count));
            if (queued.isEmpty()) {
                return;
            }
            for (QueuedRun run : queued) {
                if (System.nanoTime() >= deadline) {
                    return;
                }
                advance(run);
                count++;
            }
        }
    }

    private void advance(QueuedRun queued) {
        Item candidate = repository.nextItem(queued.previewId()).orElse(null);
        try {
            itemTransaction.executeWithoutResult(status -> process(queued, candidate));
        } catch (DataAccessException | TransactionException failure) {
            log.warn("Enrollment backfill item transaction failed for run {} ({})", queued.id(), failure.getClass().getSimpleName());
            if (candidate != null) {
                recordFailure(queued, candidate);
            }
        }
    }

    private void process(QueuedRun queued, Item candidate) {
        repository.boundWorkTransaction();
        var epoch = gate.lockEnabledSince();
        var initial = requireRun(queued.policyId(), queued.id(), false);
        Policy policy;
        try {
            policy = policies.requirePolicy(queued.organizationId(), initial.preview().actor(), queued.policyId(), true);
        } catch (DomainForbiddenException denied) {
            Run run = requireRun(queued.policyId(), queued.id(), true);
            if (inProgress(run)) {
                repository.markRun(run.id(), RunStatus.STOPPED, "ACTOR_AUTHORITY_LOST");
            }
            return;
        }
        Run run = requireRun(queued.policyId(), queued.id(), true);
        if (!inProgress(run)) {
            return;
        }
        if (!current(policy, run.preview(), epoch) || !predecessorCurrent(policy, run.preview())) {
            repository.markRun(run.id(), RunStatus.STOPPED, "POLICY_CHANGED");
            return;
        }
        Optional<Item> next = repository.nextItem(queued.previewId());
        if (next.isEmpty()) {
            repository.markRun(run.id(), RunStatus.COMPLETED, null);
            return;
        }
        if (candidate == null || !candidate.equals(next.get())) {
            return;
        }
        if (!policyRepository.authorities(List.of(candidate.namespaceId()), run.preview().actor(), false).stream()
                .anyMatch(target -> target.team() && target.active())) {
            repository.completeItem(queued.previewId(), candidate, ItemStatus.SKIPPED, "NAMESPACE_INELIGIBLE");
        } else if (candidate.sourceKey() != null && candidate.sourceKey().startsWith("public:")
                && !configuredPublicSources().contains(candidate.sourceKey())) {
            repository.completeItem(queued.previewId(), candidate, ItemStatus.SKIPPED, "ELIGIBILITY_CHANGED");
        } else {
            apply(run, candidate);
        }
        repository.markRun(run.id(), repository.nextItem(queued.previewId()).isEmpty() ? RunStatus.COMPLETED : RunStatus.RUNNING, null);
    }

    private void apply(Run run, Item item) {
        Preview preview = run.preview();
        var result = ledger.apply(new NamespaceEnrollmentGrantService.GrantRequest(preview.policyId(), preview.version(),
                item.namespaceId(), item.userId(), item.organizationMemberId(), item.externalIdentityId(), item.publicBindingId(),
                item.sourceKey(), NamespaceEnrollmentGrantService.Origin.BACKFILL, preview.actor(), run.id(), null,
                item.reconsidered(), preview.createdAt()));
        switch (result) {
            case GRANTED -> repository.completeItem(preview.id(), item, ItemStatus.GRANTED, null);
            case ALREADY_HAS_ACCESS -> repository.completeItem(preview.id(), item, ItemStatus.EXISTING_ACCESS, null);
            case RECONFIRMATION_REQUIRED -> repository.completeItem(preview.id(), item, ItemStatus.REAPPROVAL_REQUIRED, "PREVIOUSLY_REVOKED");
            case REPLACEMENT_EVIDENCE_UNVERIFIED -> repository.completeItem(preview.id(), item, ItemStatus.REAPPROVAL_REQUIRED,
                    "REPLACEMENT_EVIDENCE_UNVERIFIED");
            case INELIGIBLE -> repository.completeItem(preview.id(), item, ItemStatus.SKIPPED, "ELIGIBILITY_CHANGED");
            case STALE_POLICY -> repository.completeItem(preview.id(), item, ItemStatus.SKIPPED, "POLICY_CHANGED");
        }
    }

    private void recordFailure(QueuedRun queued, Item candidate) {
        try {
            itemTransaction.executeWithoutResult(status -> {
                repository.boundWorkTransaction();
                Run run = requireRun(queued.policyId(), queued.id(), true);
                if (inProgress(run) && repository.completeItem(queued.previewId(), candidate, ItemStatus.FAILED, "WRITE_FAILED")) {
                    repository.markRun(run.id(), repository.nextItem(queued.previewId()).isEmpty() ? RunStatus.COMPLETED : RunStatus.RUNNING, null);
                }
            });
        } catch (DataAccessException | TransactionException failure) {
            log.warn("Enrollment backfill failure could not be recorded for run {} ({})", queued.id(), failure.getClass().getSimpleName());
        }
    }

    private List<String> configuredExternalSources(long policyId) {
        List<String> publicSources = configuredPublicSources();
        return policyRepository.sourceKeys(policyId).stream()
                .filter(key -> !key.startsWith("public:") || publicSources.contains(key)).toList();
    }

    private List<String> configuredPublicSources() {
        return authentication.listOAuthProviders(null).stream().map(provider -> "public:" + provider.id()).toList();
    }

    private void markExistingAccess(UUID id, long target) {
        String cursor = null;
        while (true) {
            List<String> users = repository.eligibleUsers(id, target, cursor, PREVIEW_BATCH);
            if (users.isEmpty()) {
                return;
            }
            repository.markExisting(id, target, access.rolesForUsers(target, users).keySet());
            cursor = users.getLast();
        }
    }

    private NamespaceEnrollmentBackfillPreviewResponse previewResponse(Preview preview, int page, int size) {
        validatePage(page, size);
        var items = repository.previewItems(preview.id(), page, size);
        return new NamespaceEnrollmentBackfillPreviewResponse(preview.id(), preview.version(), preview.selection(),
                preview.expiresAt(), items.items(), items.total(), items.statusCounts(), preview.predecessorPolicyId(),
                preview.predecessorPolicyVersion());
    }

    private NamespaceEnrollmentBackfillRunResponse runResponse(Run run, Policy policy, String actor, Optional<Instant> epoch, int page, int size) {
        validatePage(page, size);
        var items = repository.items(run.preview().id(), run.stopReason(), page, size);
        long failedItems = repository.countFailures(run.preview().id());
        return new NamespaceEnrollmentBackfillRunResponse(Long.toString(run.id()), run.preview().version(), run.status(),
                retryable(run, policy, actor, epoch) && failedItems > 0, failedItems, items.items(), items.total());
    }

    private Preview requirePreview(long policyId, UUID id, String actor, boolean lock) {
        return repository.preview(policyId, id, actor, lock).orElseThrow(() -> notFound("previewNotFound"));
    }

    private boolean retentionElapsed(Preview preview) {
        return !preview.expiresAt().isAfter(previewRetentionCutoff());
    }

    private Instant previewRetentionCutoff() {
        return policyRepository.now().minus(PREVIEW_RETENTION);
    }

    private Run requireRun(long policyId, long id, boolean lock) {
        return repository.run(policyId, id, lock).orElseThrow(() -> notFound("runNotFound"));
    }

    private static boolean retryable(Run run, Policy policy, String actor, Optional<Instant> epoch) {
        return run.status() == RunStatus.COMPLETED && run.preview().actor().equals(actor) && current(policy, run.preview(), epoch);
    }

    private static boolean current(Policy policy, Preview preview, Optional<Instant> epoch) {
        return policy.status() == PolicyStatus.ACTIVE && preview.version() == policy.version()
                && epoch.filter(preview.epoch()::equals).isPresent() && policy.enabledAt() != null
                && !preview.createdAt().isBefore(policy.enabledAt());
    }

    private void requireCurrent(Policy policy, Preview preview, Optional<Instant> epoch) {
        if (epoch.isEmpty()) {
            throw conflict("disabled");
        }
        if (!current(policy, preview, epoch) || !predecessorCurrent(policy, preview)) {
            throw conflict("previewStale");
        }
    }

    private boolean predecessorCurrent(Policy policy, Preview preview) {
        return preview.selection() != Selection.REPLACEMENT || policy.audience() == Audience.ORGANIZATION
                && preview.predecessorPolicyId() != null && preview.predecessorPolicyVersion() != null
                && Objects.equals(policy.predecessorPolicyId(), preview.predecessorPolicyId())
                && Objects.equals(policy.predecessorPolicyVersion(), preview.predecessorPolicyVersion())
                && policyRepository.isArchivedPredecessor(policy.organizationId(), preview.predecessorPolicyId(),
                        preview.predecessorPolicyVersion());
    }

    private void recordBackfill(Policy policy, String actor, Preview preview, String action, Map<String, ?> detail) {
        if (preview.selection() == Selection.REPLACEMENT) {
            var fields = new LinkedHashMap<String, Object>(detail);
            fields.put("predecessorPolicyId", preview.predecessorPolicyId());
            fields.put("predecessorPolicyVersion", preview.predecessorPolicyVersion());
            policies.record(policy, actor, action, fields);
        } else {
            policies.record(policy, actor, action, detail);
        }
    }

    private static boolean inProgress(Run run) {
        return run.status() == RunStatus.PENDING || run.status() == RunStatus.RUNNING;
    }

    private static List<String> normalized(List<String> users) {
        return users == null ? List.of() : users.stream().distinct().sorted().toList();
    }
}
