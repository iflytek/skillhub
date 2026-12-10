package com.iflytek.skillhub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.domain.organization.NamespaceEntitlementRepository;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.NamespaceEnrollmentDtos.*;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.repository.NamespaceEnrollmentPolicyRepository;
import com.iflytek.skillhub.repository.NamespaceEnrollmentPolicyRepository.ImpactPreview;
import com.iflytek.skillhub.repository.NamespaceEnrollmentPolicyRepository.Policy;
import com.iflytek.skillhub.repository.NamespaceEnrollmentPolicyRepository.TargetAuthority;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Policy, configuration and withdrawal use cases shared by the two management boundaries. */
@Service
public class NamespaceEnrollmentPolicyService {
    private static final String ERROR = "error.namespace.enrollment.";
    private static final Duration IMPACT_TTL = Duration.ofMinutes(15);

    private final NamespaceEnrollmentPolicyRepository repository;
    private final NamespaceEnrollmentGate gate;
    private final NamespaceEnrollmentGrantService ledger;
    private final NamespaceEnrollmentAutomaticProcessor automatic;
    private final NamespaceEntitlementRepository entitlements;
    private final AuthMethodCatalog authentication;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final ObjectMapper json;

    public NamespaceEnrollmentPolicyService(NamespaceEnrollmentPolicyRepository repository, NamespaceEnrollmentGate gate,
            NamespaceEnrollmentGrantService ledger, NamespaceEnrollmentAutomaticProcessor automatic,
            NamespaceEntitlementRepository entitlements, AuthMethodCatalog authentication, AuditLogService audit,
            RequestIdAccessor requestIds, ObjectMapper json) {
        this.repository = repository;
        this.gate = gate;
        this.ledger = ledger;
        this.automatic = automatic;
        this.entitlements = entitlements;
        this.authentication = authentication;
        this.audit = audit;
        this.requestIds = requestIds;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public NamespaceEnrollmentPolicyListResponse list(String org, String actor) {
        requireAuthority(org, actor, false);
        boolean enabled = gate.enabledSince().isPresent();
        var sources = sourceCatalog(org);
        var policies = new ArrayList<NamespaceEnrollmentPolicyResponse>();
        for (Policy policy : repository.policies(org)) {
            var requiredTargets = org == null ? List.<Long>of() : policyTargetIds(policy);
            if (org == null || ownsAll(repository.authorities(requiredTargets, actor, false), requiredTargets)) {
                policies.add(response(policy, displayTargets(policy), sources, enabled));
            }
        }
        return new NamespaceEnrollmentPolicyListResponse(enabled, policies);
    }

    @Transactional(readOnly = true)
    public NamespaceEnrollmentPolicyResponse get(String org, String actor, long id) {
        Policy policy = requirePolicy(org, actor, id, false);
        return response(policy, displayTargets(policy), sourceCatalog(org), gate.enabledSince().isPresent());
    }

    @Transactional(readOnly = true)
    public NamespaceEnrollmentTargetPageResponse searchTargets(String org, String actor, String query, int page, int size) {
        requireAuthority(org, actor, false);
        validatePage(page, size);
        var result = repository.searchTargets(query, actor, org == null, page, size);
        return new NamespaceEnrollmentTargetPageResponse(result.items(), result.total());
    }

    @Transactional(readOnly = true)
    public List<NamespaceEnrollmentSourceResponse> sources(String actor) {
        requireAuthority(null, actor, false);
        return sourceCatalog(null).values().stream().sorted(Comparator.comparing(NamespaceEnrollmentSourceResponse::id)).toList();
    }

    @Transactional
    public NamespaceEnrollmentPolicyResponse create(String org, String actor, NamespaceEnrollmentCreatePolicyRequest request) {
        requireAuthority(org, actor, true);
        if ((org != null) != (request.audience() == Audience.ORGANIZATION)) {
            throw badRequest("invalidAudience");
        }
        if (request.role() != null && !request.role().equals("MEMBER")) {
            throw badRequest("memberOnly");
        }
        if (request.audience() == Audience.ALL_ACCOUNTS && !request.confirmAllAccounts()) {
            throw badRequest("confirmationRequired");
        }
        Long predecessorId = request.predecessorPolicyId();
        Long predecessorVersion = request.predecessorPolicyVersion();
        if ((predecessorId == null) != (predecessorVersion == null) || predecessorId != null && org == null) {
            throw badRequest("invalidPredecessor");
        }
        if (predecessorId != null && !repository.isArchivedPredecessor(org, predecessorId, predecessorVersion)) {
            throw conflict("predecessorUnavailable");
        }
        var targets = sorted(request.targetNamespaceIds());
        var keys = sorted(request.sourceIds());
        var sources = sourceCatalog(org);
        validateSources(request.audience(), keys, sources, List.of());
        requireTargets(org, actor, targets, targets, true);
        validateConflict(0, targets);
        Instant now = repository.now();
        Policy policy = repository.insertPolicy(org, request.audience(), now, predecessorId, predecessorVersion);
        repository.replaceTargets(policy.id(), List.of(), targets, false, now);
        repository.replaceSources(policy.id(), keys);
        var details = new LinkedHashMap<String, Object>(Map.of("audience", request.audience(), "namespaceIds", targets,
                "sourceIds", keys));
        if (predecessorId != null) {
            details.put("predecessorPolicyId", predecessorId);
            details.put("predecessorPolicyVersion", predecessorVersion);
        }
        record(policy, actor, "POLICY_CREATED", details);
        return response(policy, displayTargets(policy), sources, gate.enabledSince().isPresent());
    }

    @Transactional
    public NamespaceEnrollmentPolicyResponse enable(String org, String actor, long id, long version) {
        requireAuthority(org, actor, false);
        requireEnabled(true);
        Policy policy = scopedPolicy(org, id, true);
        requireAuthority(org, actor, true);
        var targets = repository.configuredTargetIds(id);
        requireTargets(org, actor, targets, targets, true);
        requireVersion(policy, version);
        if (policy.status() != PolicyStatus.DRAFT && policy.status() != PolicyStatus.PAUSED) {
            throw conflict("invalidState");
        }
        var sources = sourceCatalog(org);
        validateSources(policy.audience(), repository.sourceKeys(id), sources, List.of());
        validateConflict(id, targets);
        Instant now = repository.now();
        repository.replaceTargets(id, targets, targets, true, now);
        repository.transition(id, PolicyStatus.ACTIVE, now, now);
        Policy updated = scopedPolicy(org, id, false);
        record(updated, actor, "POLICY_ENABLED", Map.of("namespaceIds", targets));
        return response(updated, displayTargets(updated), sources, true);
    }

    @Transactional
    public NamespaceEnrollmentPolicyResponse pause(String org, String actor, long id, long version) {
        Policy policy = requirePolicy(org, actor, id, true);
        requireVersion(policy, version);
        if (policy.status() != PolicyStatus.ACTIVE) {
            throw conflict("invalidState");
        }
        repository.transition(id, PolicyStatus.PAUSED, policy.enabledAt(), repository.now());
        Policy updated = scopedPolicy(org, id, false);
        record(updated, actor, "POLICY_PAUSED", Map.of());
        return response(updated, displayTargets(updated), sourceCatalog(org), gate.enabledSince().isPresent());
    }

    @Transactional
    public NamespaceEnrollmentImpactResponse previewImpact(String org, String actor, long id, NamespaceEnrollmentImpactRequest request) {
        requireAuthority(org, actor, false);
        Policy policy = scopedPolicy(org, id, true);
        requireAuthority(org, actor, true);
        var change = change(policy, actor, request.action(), request.targetNamespaceIds(), request.sourceIds());
        requireVersion(policy, request.version());
        var impact = repository.impact(id, change.removedTargets(), change.removedSources(), request.action() == ImpactAction.ARCHIVE);
        var preview = new ImpactPreview(UUID.randomUUID(), id, policy.version(), actor, request.action(), change.targets(),
                change.sources(), repository.now().plus(IMPACT_TTL), null, impact.grants(), impact.fingerprint());
        repository.saveImpactPreview(preview);
        return new NamespaceEnrollmentImpactResponse(preview.id(), preview.version(), preview.action(), preview.expiresAt(),
                impact.accounts(), impact.grants(), GrantSource.DEFAULT_ENROLLMENT);
    }

    @Transactional
    public NamespaceEnrollmentPolicyResponse applyImpact(String org, String actor, long id, NamespaceEnrollmentImpactConfirmRequest request) {
        requireAuthority(org, actor, false);
        Policy policy = scopedPolicy(org, id, true);
        requireAuthority(org, actor, true);
        if (!request.confirmed()) {
            throw badRequest("confirmationRequired");
        }
        requireVersion(policy, request.version());
        var preview = repository.impactPreview(id, request.previewId(), actor)
                .orElseThrow(() -> notFound("previewNotFound"));
        if (preview.consumedAt() != null || preview.version() != policy.version()) {
            throw conflict("previewStale");
        }
        var change = change(policy, actor, preview.action(), preview.targets(), preview.sources());
        boolean archive = preview.action() == ImpactAction.ARCHIVE;
        var impact = repository.impact(id, change.removedTargets(), change.removedSources(), archive);
        Instant now = repository.now();
        if (!now.isBefore(preview.expiresAt())) {
            throw conflict("previewStale");
        }
        if (impact.grants() != preview.grants() || !impact.fingerprint().equals(preview.fingerprint())) {
            throw conflict("impactChanged");
        }
        ledger.terminatePolicyGrants(id, change.removedTargets(), change.removedSources(), archive, actor,
                archive ? "POLICY_ARCHIVED" : "POLICY_SCOPE_REMOVED");
        repository.replaceTargets(id, change.oldTargets(), change.targets(), !archive && policy.status() != PolicyStatus.DRAFT, now);
        repository.replaceSources(id, change.sources());
        Instant startsAt = policy.status() == PolicyStatus.ACTIVE && !archive ? now : policy.enabledAt();
        repository.transition(id, archive ? PolicyStatus.ARCHIVED : policy.status(), startsAt, now);
        repository.consumeImpactPreview(preview.id(), now);
        Policy updated = scopedPolicy(org, id, false);
        record(updated, actor, archive ? "POLICY_ARCHIVED" : "POLICY_UPDATED", Map.of("affectedAccounts", impact.accounts(),
                "affectedGrants", impact.grants(), "namespaceIds", change.targets(), "sourceIds", change.sources(),
                "removedNamespaceIds", change.removedTargets(), "removedSourceIds", change.removedSources()));
        return response(updated, displayTargets(updated), sourceCatalog(org), gate.enabledSince().isPresent());
    }

    @Transactional(readOnly = true)
    public NamespaceEnrollmentGrantPageResponse listGrants(String org, String actor, long id, Long namespaceId,
            String userId, int page, int size) {
        requirePolicy(org, actor, id, false);
        validatePage(page, size);
        var result = repository.grants(id, actor, org == null, namespaceId, userId, page, size);
        return new NamespaceEnrollmentGrantPageResponse(result.items(), result.total());
    }

    @Transactional
    public NamespaceEnrollmentGrantResponse revoke(String org, String actor, long id, long grantId, long version) {
        requireAuthority(org, actor, false);
        Policy policy = scopedPolicy(org, id, true);
        requireAuthority(org, actor, true);
        var grant = repository.grant(id, grantId).orElseThrow(() -> notFound("grantNotFound"));
        var targets = new TreeSet<>(repository.configuredTargetIds(id));
        targets.add(grant.namespaceId());
        requireTargets(org, actor, targets, List.of(), true);
        requireVersion(policy, version);
        if (grant.status() != GrantStatus.REVOKED) {
            ledger.revoke(id, grant.namespaceId(), grant.userId(), grant.id(), actor);
        }
        return repository.grant(id, grantId).orElseThrow(() -> notFound("grantNotFound"));
    }

    @Transactional(readOnly = true)
    public NamespaceEnrollmentMemberAccessResponse memberAccess(String org, String actor, String slug, String userId) {
        requireAuthority(org, actor, false);
        long namespaceId = repository.teamId(slug).orElseThrow(() -> notFound("grantNotFound"));
        requireTargets(org, actor, List.of(namespaceId), List.of(namespaceId), false);
        var grants = new ArrayList<NamespaceEnrollmentGrantResponse>();
        for (Policy policy : repository.policies(org)) {
            var targets = policyTargetIds(policy);
            if (targets.contains(namespaceId) && (org == null || ownsAll(repository.authorities(targets, actor, false), targets))) {
                grants.addAll(repository.grants(policy.id(), actor, org == null, namespaceId, userId, 0, 50).items());
            }
        }
        // A tenant administrator sees member evidence only for someone tied to that tenant or its policy history.
        if (org != null && grants.isEmpty() && !repository.organizationSubject(org, userId)) {
            throw notFound("grantNotFound");
        }
        String directoryRole = entitlements.findActiveUserGrants(userId).stream()
                .filter(grant -> grant.namespaceId().equals(namespaceId)).map(NamespaceEntitlementRepository.UserGrant::role)
                .reduce(com.iflytek.skillhub.domain.namespace.NamespaceAccessService::higher).map(NamespaceRole::name).orElse(null);
        return new NamespaceEnrollmentMemberAccessResponse(namespaceId, userId, repository.manualRole(namespaceId, userId), directoryRole,
                List.copyOf(grants));
    }

    @Transactional(readOnly = true)
    public NamespaceEnrollmentAuditPageResponse listAudit(String org, String actor, long id,
            String userId, Long namespaceId, String sourceKey, String action, Long revision, String result, int page, int size) {
        requirePolicy(org, actor, id, false);
        if (org != null) {
            requireTargets(org, actor, repository.historicalTargetIds(id), List.of(), false);
        }
        validatePage(page, size);
        var audit = repository.audit(id, userId, namespaceId, sourceKey, action, revision, result, page, size);
        return new NamespaceEnrollmentAuditPageResponse(audit.items(), audit.total());
    }

    @Transactional(readOnly = true)
    public NamespaceEnrollmentWorkPageResponse listWork(String org, String actor, long id, int page, int size) {
        requirePolicy(org, actor, id, false);
        validatePage(page, size);
        var result = repository.work(id, actor, org == null, page, size);
        return new NamespaceEnrollmentWorkPageResponse(result.items(), result.total());
    }

    @Transactional
    public NamespaceEnrollmentWorkResponse retryWork(String org, String actor, long id, long workId) {
        requireAuthority(org, actor, false);
        requireEnabled(true);
        Policy policy = requirePolicy(org, actor, id, true);
        var work = repository.work(id, workId).orElseThrow(() -> notFound("workNotFound"));
        requireActive(policy);
        requireTargets(org, actor, List.of(work.namespaceId()), List.of(work.namespaceId()), false);
        requireVersion(policy, work.version());
        if (!automatic.retryFailed(id, workId)) {
            throw conflict("invalidState");
        }
        record(policy, actor, "WORK_RETRIED", Map.of("workId", workId, "namespaceId", work.namespaceId(), "userId", work.userId()));
        return repository.work(id, workId).orElseThrow(() -> notFound("workNotFound"));
    }

    Policy requirePolicy(String org, String actor, long id, boolean lock) {
        requireAuthority(org, actor, false);
        Policy policy = scopedPolicy(org, id, lock);
        if (lock) {
            requireAuthority(org, actor, true);
        }
        requireTargets(org, actor, policyTargetIds(policy), List.of(), lock);
        return policy;
    }

    void requireTargets(String org, String actor, Collection<Long> targets, Collection<Long> active, boolean lock) {
        if (lock) {
            repository.authorities(targets, actor, true);
        }
        var rows = repository.authorities(targets, actor, false);
        if (org != null && !ownsAll(rows, targets)) {
            throw new DomainForbiddenException(ERROR + "forbidden");
        }
        Set<Long> usable = rows.stream().filter(TargetAuthority::active).filter(TargetAuthority::team)
                .map(TargetAuthority::id).collect(Collectors.toSet());
        if (!usable.containsAll(active)) {
            throw badRequest("targetInvalid");
        }
    }

    Instant requireEnabled(boolean lock) {
        return (lock ? gate.lockEnabledSince() : gate.enabledSince()).orElseThrow(() -> conflict("disabled"));
    }

    void record(Policy policy, String actor, String action, Map<String, ?> detail) {
        var fields = new LinkedHashMap<String, Object>(detail);
        fields.put("revision", policy.version());
        fields.put("organizationId", policy.organizationId());
        try {
            audit.recordNamespaceEnrollmentPolicy(actor, "NAMESPACE_ENROLLMENT_" + action, policy.id(),
                    policy.organizationId(), requestIds.current(), json.writeValueAsString(fields));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize enrollment audit details", ex);
        }
    }

    static void requireVersion(Policy policy, long version) {
        if (policy.version() != version) {
            throw conflict("staleVersion");
        }
    }

    static void requireActive(Policy policy) {
        if (policy.status() != PolicyStatus.ACTIVE) {
            throw conflict("invalidState");
        }
    }

    static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw badRequest("invalidPage");
        }
    }

    static DomainBadRequestException badRequest(String key) {
        return new DomainBadRequestException(ERROR + key);
    }

    static DomainConflictException conflict(String key) {
        return new DomainConflictException(ERROR + key);
    }

    static DomainNotFoundException notFound(String key) {
        return new DomainNotFoundException(ERROR + key);
    }

    private void requireAuthority(String org, String actor, boolean lock) {
        if (!repository.hasAuthority(org, actor, lock)) {
            throw new DomainForbiddenException(ERROR + "forbidden");
        }
    }

    private List<Long> policyTargetIds(Policy policy) {
        return policy.status() == PolicyStatus.ARCHIVED ? repository.historicalTargetIds(policy.id())
                : repository.configuredTargetIds(policy.id());
    }

    private static boolean ownsAll(List<TargetAuthority> rows, Collection<Long> targets) {
        return rows.size() == targets.size() && rows.stream().allMatch(TargetAuthority::owned);
    }

    private Policy scopedPolicy(String org, long id, boolean lock) {
        return repository.policy(org, id, lock).orElseThrow(() -> notFound("policyNotFound"));
    }

    private void validateConflict(long policyId, Collection<Long> targets) {
        if (repository.conflicts(policyId, targets)) {
            throw conflict("targetConflict");
        }
    }

    private Map<String, NamespaceEnrollmentSourceResponse> sourceCatalog(String org) {
        if (org != null) {
            return Map.of();
        }
        var sources = new ArrayList<>(repository.enterpriseSources());
        authentication.listOAuthProviders(null).forEach(provider -> sources.add(
                new NamespaceEnrollmentSourceResponse("public:" + provider.id(), provider.name(), SourceKind.PUBLIC)));
        return sources.stream().collect(Collectors.toMap(NamespaceEnrollmentSourceResponse::id, Function.identity()));
    }

    private static void validateSources(Audience audience, List<String> requested,
            Map<String, NamespaceEnrollmentSourceResponse> configured, Collection<String> retainable) {
        if (audience != Audience.EXTERNAL_SOURCES) {
            if (!requested.isEmpty()) {
                throw badRequest("invalidAudience");
            }
        } else if (requested.isEmpty() || requested.stream().anyMatch(id -> !configured.containsKey(id) && !retainable.contains(id))) {
            throw badRequest("sourceInvalid");
        }
    }

    private Change change(Policy policy, String actor, ImpactAction action, List<Long> requestedTargets, List<String> requestedSources) {
        if (policy.status() == PolicyStatus.ARCHIVED) {
            throw conflict("invalidState");
        }
        long id = policy.id();
        var oldTargets = repository.configuredTargetIds(id);
        var oldSources = repository.sourceKeys(id);
        if (action == ImpactAction.ARCHIVE) {
            requireTargets(policy.organizationId(), actor, oldTargets, List.of(), true);
            return new Change(oldTargets, List.of(), List.of(), oldTargets, oldSources);
        }
        var targets = sorted(requestedTargets);
        if (targets.isEmpty()) {
            throw badRequest("targetInvalid");
        }
        var sources = sorted(requestedSources);
        if (!oldSources.containsAll(sources)) {
            throw badRequest("sourceExpansion");
        }
        var all = new TreeSet<>(oldTargets);
        all.addAll(targets);
        requireTargets(policy.organizationId(), actor, all, targets, true);
        validateConflict(id, targets);
        validateSources(policy.audience(), sources, sourceCatalog(policy.organizationId()), oldSources);
        return new Change(oldTargets, targets, sources, difference(oldTargets, targets), difference(oldSources, sources));
    }

    private List<NamespaceEnrollmentTargetResponse> displayTargets(Policy policy) {
        return repository.targets(policy.id(), policy.status() == PolicyStatus.ARCHIVED);
    }

    private NamespaceEnrollmentPolicyResponse response(Policy policy, List<NamespaceEnrollmentTargetResponse> targets,
            Map<String, NamespaceEnrollmentSourceResponse> catalog, boolean enabled) {
        var sources = repository.sourceKeys(policy.id()).stream().map(key -> catalog.getOrDefault(key,
                new NamespaceEnrollmentSourceResponse(key, key, key.startsWith("public:") ? SourceKind.PUBLIC : SourceKind.ENTERPRISE))).toList();
        return new NamespaceEnrollmentPolicyResponse(policy.id(), policy.version(), policy.audience(), policy.organizationId(),
                policy.status(), targets, sources, enabled, true, policy.predecessorPolicyId(), policy.predecessorPolicyVersion());
    }

    private static <T extends Comparable<T>> List<T> sorted(List<T> items) {
        return items == null ? List.of() : items.stream().distinct().sorted().toList();
    }

    private static <T> List<T> difference(List<T> current, List<T> retained) {
        var ids = new HashSet<>(retained);
        return current.stream().filter(item -> !ids.contains(item)).toList();
    }

    private record Change(List<Long> oldTargets, List<Long> targets, List<String> sources,
                          List<Long> removedTargets, List<String> removedSources) {}
}
