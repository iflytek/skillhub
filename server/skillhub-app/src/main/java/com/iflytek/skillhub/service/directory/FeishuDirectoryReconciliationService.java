package com.iflytek.skillhub.service.directory;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_DIRECTORY_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_DIRECTORY_CONNECTIONS;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.config.DirectoryPullProperties;
import com.iflytek.skillhub.config.DirectoryPullProperties.Profile;
import com.iflytek.skillhub.config.FeishuDirectoryProperties;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.DirectoryConnection;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionProtocol;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionRepository;
import com.iflytek.skillhub.domain.organization.DirectoryConnectionStatus;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.organization.DirectoryReconciliationRepository;
import com.iflytek.skillhub.domain.organization.DirectoryReconciliationRepository.Run;
import com.iflytek.skillhub.domain.organization.DirectoryReconciliationRepository.Source;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.organization.OrganizationRepository;
import com.iflytek.skillhub.domain.organization.OrganizationStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.Action;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.DirectoryPullProfile;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.DirectoryRemovalReview;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.FeishuDirectoryChange;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.FeishuDirectoryIndex;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.FeishuDirectoryRun;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.FeishuDirectorySource;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.RunStatus;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.service.directory.FeishuDirectoryClient.Snapshot;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class FeishuDirectoryReconciliationService {

    public static final Duration PREVIEW_LIFETIME = Duration.ofMinutes(15);

    private final DirectoryConnectionRepository connections;
    private final DirectoryReconciliationRepository runs;
    private final DirectoryReconciliationFacts facts;
    private final FeishuDirectoryClient client;
    private final FeishuDirectoryProperties settings;
    private final DirectoryPullProperties pull;
    private final LdapSnapshotReader ldap;
    private final WorkplaceSnapshotReader workplace;
    private final OrganizationRepository organizations;
    private final OrganizationAuthorizationService authorization;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final TransactionTemplate transactions;
    private final EntityManager entityManager;
    private final ObjectMapper mapper;
    private final Clock clock;

    public FeishuDirectoryReconciliationService(
            DirectoryConnectionRepository connections,
            DirectoryReconciliationRepository runs,
            DirectoryReconciliationFacts facts,
            FeishuDirectoryClient client,
            FeishuDirectoryProperties settings,
            DirectoryPullProperties pull,
            LdapSnapshotReader ldap,
            WorkplaceSnapshotReader workplace,
            OrganizationRepository organizations,
            OrganizationAuthorizationService authorization,
            AuditLogService audit,
            RequestIdAccessor requestIds,
            PlatformTransactionManager manager,
            EntityManager entityManager,
            ObjectMapper mapper,
            Clock clock
    ) {
        this.connections = connections;
        this.runs = runs;
        this.facts = facts;
        this.client = client;
        this.settings = settings;
        this.pull = pull;
        this.ldap = ldap;
        this.workplace = workplace;
        this.organizations = organizations;
        this.authorization = authorization;
        this.audit = audit;
        this.requestIds = requestIds;
        this.transactions = new TransactionTemplate(manager);
        this.entityManager = entityManager;
        this.mapper = mapper;
        this.clock = clock;
    }

    public FeishuDirectoryIndex index(String organization, String actor) {
        authorization.requireAllowed(organization, actor, VIEW_DIRECTORY_CONNECTIONS);
        var configured = runs.list(organization);
        List<FeishuDirectorySource> sources = configured.stream()
                .map(source -> response(connection(new Scope(organization, source.connectionId()), false), source))
                .toList();
        var profiles = pull.getProfiles().entrySet().stream().filter(entry -> entry.getValue().available(organization))
                .filter(entry -> configured.stream().noneMatch(source -> source.profile().equals(entry.getKey())))
                .map(entry -> new DirectoryPullProfile(entry.getKey(), entry.getValue().protocol(), entry.getValue().scope()))
                .toList();
        return new FeishuDirectoryIndex(settings.allows(organization), sources, profiles,
                pull.isSchedulingEnabled(), runs.receipts(organization));
    }

    public FeishuDirectorySource create(String organization, String actor, String groupId) {
        requireManager(organization, actor);
        if (!settings.allows(organization)) {
            throw disabled();
        }
        return create(organization, actor, new Selection("feishu", DirectoryConnectionProtocol.FEISHU,
                settings.getAppId(), groupId, null));
    }

    public FeishuDirectorySource createProfile(String organization, String actor, String key) {
        requireManager(organization, actor);
        Profile profile = pull.getProfiles().get(key);
        if (profile == null || !profile.available(organization)) {
            throw disabled();
        }
        return create(organization, actor, new Selection(key, profile.protocol(), pull.identity(profile), profile.scope(), profile));
    }

    private FeishuDirectorySource create(String organization, String actor, Selection selected) {
        requireUnconfigured(organization, selected.key());
        DirectorySnapshot snapshot = verify(selected, null);
        return transactions.execute(ignored -> {
            requireOrganization(organization);
            requireManager(organization, actor);
            requireUnconfigured(organization, selected.key());
            DirectoryConnection connection = connections.save(DirectoryConnection.createPull(
                    organization, actor, selected.protocol(), clock.instant()));
            entityManager.flush();
            Scope scope = new Scope(organization, connection.getId());
            runs.insert(scope, selected.appId(), selected.groups(), selected.key(), snapshot.scopeFingerprint(),
                    snapshot.people().size());
            Source source = source(scope);
            if (!selected.equals(selection(connection, source))) {
                throw stale();
            }
            record(scope, actor, selected.protocol() + "_DIRECTORY_CREATED", connection.getId(), null);
            return response(connection, source);
        });
    }

    private void requireUnconfigured(String organization, String key) {
        if (runs.list(organization).stream().anyMatch(source -> source.profile().equals(key))) {
            throw new DomainConflictException("error.directory.reconciliation.configured");
        }
    }

    public FeishuDirectorySource test(Scope scope, String actor) {
        return test(scope, actor, false);
    }

    public FeishuDirectorySource activate(Scope scope, String actor) {
        return test(scope, actor, true);
    }

    private FeishuDirectorySource test(Scope scope, String actor, boolean activate) {
        requireManager(scope.organizationId(), actor);
        var before = state(scope, false);
        var snapshot = verify(before.selected(), before.source().scopeFingerprint());
        return transactions.execute(ignored -> {
            var current = locked(scope, actor, before);
            if (activate) {
                current.connection().activate(clock.instant());
                record(scope, actor, current.selected().protocol() + "_DIRECTORY_ACTIVATED", scope.connectionId(), null);
            }
            return response(current.connection(), current.source(), snapshot.people().size());
        });
    }

    public FeishuDirectorySource suspend(Scope scope, String actor) {
        return transactions.execute(ignored -> {
            requireManager(scope.organizationId(), actor);
            DirectoryConnection connection = connection(scope, true);
            connection.suspend(clock.instant());
            runs.schedule(scope, null, null);
            record(scope, actor, connection.getProtocol() + "_DIRECTORY_SUSPENDED", scope.connectionId(), null);
            return response(connection, source(scope));
        });
    }

    public FeishuDirectorySource schedule(Scope scope, String actor, Integer minutes) {
        return transactions.execute(ignored -> {
            requireManager(scope.organizationId(), actor);
            var connection = connection(scope, true);
            if (minutes != null) {
                requireActive(connection);
                if (!pull.isSchedulingEnabled() || selection(connection, source(scope)) == null) {
                    throw disabled();
                }
            }
            runs.schedule(scope, minutes, minutes == null ? null : clock.instant());
            record(scope, actor, "DIRECTORY_SCHEDULE_" + (minutes == null ? "PAUSED" : "ENABLED"),
                    scope.connectionId(), null);
            return response(connection, source(scope));
        });
    }

    public FeishuDirectoryRun preview(Scope scope, String actor) {
        requireManager(scope.organizationId(), actor);
        return preview(scope, actor, false);
    }

    void scheduledPreview(Scope scope) {
        if (pull.isSchedulingEnabled()) {
            preview(scope, null, true);
        }
    }

    private FeishuDirectoryRun preview(Scope scope, String actor, boolean scheduled) {
        Lease lease = transactions.execute(ignored -> {
            var current = state(scope, true);
            var source = current.source();
            if (scheduled && (source.intervalMinutes() == null || source.nextAt() == null
                    || source.nextAt().isAfter(clock.instant()))) {
                return null;
            }
            requireActive(current.connection());
            long generation = runs.claim(scope);
            if (generation == 0) {
                if (scheduled) {
                    return null;
                }
                throw stale();
            }
            return new Lease(current, generation, System.nanoTime());
        });
        if (lease == null) {
            return null;
        }
        try {
            DirectorySnapshot snapshot = read(lease.before().selected(), lease.before().source().scopeFingerprint());
            return transactions.execute(ignored -> {
                var current = recheck(scope, actor, lease);
                var local = facts.load(scope, snapshot, false);
                var changes = facts.changes(local, snapshot);
                Payload payload = new Payload(null, snapshot, local.version(), changes, null, local.originalMembers(),
                        local.clearsGroup(snapshot), scheduled, current.selected().revision());
                return publish(scope, actor, lease, changes.isEmpty() ? RunStatus.NO_CHANGES : RunStatus.READY, payload, null);
            });
        } catch (DirectoryReadFailure failure) {
            return failed(scope, actor, lease, scheduled, failure);
        } finally {
            runs.release(scope, lease.generation());
        }
    }

    private FeishuDirectoryRun failed(Scope scope, String actor, Lease lease, boolean scheduled,
                                      DirectoryReadFailure failure) {
        return transactions.execute(ignored -> {
            recheck(scope, actor, lease);
            return publish(scope, actor, lease, RunStatus.FAILED,
                    new Payload(null, null, null, List.of(), failure.code(), 0, false, scheduled, 0), failure);
        });
    }

    private FeishuDirectoryRun publish(Scope scope, String actor, Lease lease, RunStatus status,
                                       Payload payload, DirectoryReadFailure failure) {
        var before = lease.before();
        Source source = before.source();
        Instant now = clock.instant();
        String alert = status == RunStatus.READY ? "REVIEW" : payload.errorCode();
        boolean retryable = failure != null && failure.retryable();
        Instant next = null;
        if (source.intervalMinutes() != null) {
            if (failure == null) {
                next = now.plus(Duration.ofMinutes(source.intervalMinutes()));
            } else if (retryable && source.failures() < 3 && failure.retryAfterSeconds() <= 604800) {
                next = now.plusSeconds(Math.max(60L << source.failures(), failure.retryAfterSeconds()));
            }
        }
        DirectorySnapshot snapshot = payload.directory();
        runs.publish(scope, now, Duration.ofNanos(System.nanoTime() - lease.started()).toMillis(), alert, retryable,
                next, snapshot == null ? null : snapshot.people().size(), snapshot == null ? null : snapshot.scopeFingerprint());
        Run run = new Run(UUID.randomUUID().toString(), status.name(), before.authority(),
                source.revision() + 1, now, encode(payload));
        runs.insertRun(scope, run);
        record(scope, actor, before.connection().getProtocol() + "_DIRECTORY_" + status.name(), run.id(), payload.changes().size());
        return view(run, payload, false);
    }

    public List<FeishuDirectoryRun> history(Scope scope, String actor) {
        authorization.requireAllowed(scope.organizationId(), actor, VIEW_DIRECTORY_CONNECTIONS);
        var current = state(scope, false);
        return runs.listRuns(scope).stream().map(run -> {
            Payload payload = decode(run);
            return view(run, payload, RunStatus.READY.name().equals(run.status()) && !isCurrent(run, payload, current));
        }).toList();
    }

    public FeishuDirectoryRun apply(Scope scope, String actor, String runId, DirectoryRemovalReview review) {
        requireManager(scope.organizationId(), actor);
        Run initial = run(scope, runId);
        Payload payload = decode(initial);
        Lease lease = transactions.execute(ignored -> {
            var current = state(scope, true);
            requireActive(current.connection());
            Run run = run(scope, runId);
            if (RunStatus.APPLIED.name().equals(run.status())) {
                return null;
            }
            if (!isCurrent(run, payload, current)) {
                throw stale();
            }
            if (payload.requiresRemovalReview() && (review == null || !current.source().groupId().equals(review.groupId())
                    || review.originalMembers() != payload.originalMembers() || review.removedRelationships() != payload.removed())) {
                throw new DomainConflictException("error.directory.reconciliation.review");
            }
            long generation = runs.claim(scope);
            if (generation == 0) {
                throw stale();
            }
            return new Lease(current, generation, System.nanoTime());
        });
        if (lease == null) {
            return view(run(scope, runId), payload, false);
        }
        try {
            // No transaction or locks are held during the independent full read.
            var fresh = read(lease.before().selected(), lease.before().source().scopeFingerprint());
            if (!fresh.equals(payload.directory())) {
                throw new DirectoryReadFailure("STALE_PREVIEW");
            }
            return transactions.execute(ignored -> {
                var current = recheck(scope, actor, lease);
                var local = facts.load(scope, fresh, true);
                if (!local.version().equals(payload.localVersion()) || !isCurrent(run(scope, runId), payload, current)) {
                    throw new DirectoryReadFailure("STALE_PREVIEW");
                }
                facts.apply(scope, local, fresh, clock.instant());
                runs.advance(scope, clock.instant());
                runs.markApplied(scope, runId);
                record(scope, actor, current.connection().getProtocol() + "_DIRECTORY_APPLIED", runId, payload.changes().size());
                return view(run(scope, runId), payload, false);
            });
        } catch (DirectoryReadFailure failure) {
            failed(scope, actor, lease, false, failure);
            if ("STALE_PREVIEW".equals(failure.code())) {
                throw stale();
            }
            throw new DomainConflictException("error.directory.reconciliation.upstream", failure.code());
        } finally {
            runs.release(scope, lease.generation());
        }
    }

    private ConnectionState state(Scope scope, boolean lock) {
        var connection = connection(scope, lock);
        var source = source(scope);
        return new ConnectionState(connection, connection.getAuthorityVersion(), source, selection(connection, source));
    }

    private ConnectionState locked(Scope scope, String actor, ConnectionState before) {
        requireOrganization(scope.organizationId());
        var current = state(scope, true);
        if (actor != null) {
            requireManager(scope.organizationId(), actor);
        }
        if (current.authority() != before.authority() || current.source().revision() != before.source().revision()
                || !Objects.equals(current.selected(), before.selected())) {
            throw stale();
        }
        return current;
    }

    private ConnectionState recheck(Scope scope, String actor, Lease lease) {
        var current = locked(scope, actor, lease.before());
        requireActive(current.connection());
        if (!runs.ownsLease(scope, lease.generation()) || actor == null && !pull.isSchedulingEnabled()) {
            throw stale();
        }
        return current;
    }

    private boolean isCurrent(Run run, Payload payload, ConnectionState state) {
        return RunStatus.READY.name().equals(run.status()) && payload.directory() != null
                && state.connection().getStatus() == DirectoryConnectionStatus.ACTIVE
                && state.selected() != null && state.selected().revision() == payload.profileRevision()
                && run.authorityVersion() == state.authority() && run.sourceRevision() == state.source().revision()
                && clock.instant().isBefore(run.createdAt().plus(PREVIEW_LIFETIME));
    }

    private void requireOrganization(String organization) {
        var org = organizations.findByIdForUpdate(organization)
                .orElseThrow(() -> new DomainNotFoundException("error.organization.not-found"));
        if (org.getStatus() != OrganizationStatus.ACTIVE) {
            throw new DomainConflictException("error.organization.inactive");
        }
    }

    private void requireManager(String organization, String actor) {
        authorization.requireAllowed(organization, actor, MANAGE_DIRECTORY_CONNECTIONS);
    }

    private void requireActive(DirectoryConnection connection) {
        if (connection.getStatus() != DirectoryConnectionStatus.ACTIVE) {
            throw new DomainConflictException("error.directory.connection.inactive");
        }
    }

    private DirectoryConnection connection(Scope scope, boolean lock) {
        var found = lock ? connections.findByOrganizationIdAndIdForUpdate(scope.organizationId(), scope.connectionId())
                : connections.findByOrganizationIdAndId(scope.organizationId(), scope.connectionId());
        return found.filter(connection -> connection.getProtocol() != DirectoryConnectionProtocol.SCIM_2_0)
                .orElseThrow(() -> new DomainNotFoundException("error.directory.connection.not-found"));
    }

    private Source source(Scope scope) {
        return runs.find(scope)
                .orElseThrow(() -> new DomainNotFoundException("error.directory.connection.not-found"));
    }

    private Run run(Scope scope, String id) {
        return runs.findRun(scope, id)
                .orElseThrow(() -> new DomainNotFoundException("error.directory.connection.not-found"));
    }

    private DirectorySnapshot read(Selection selected, String expectedScope) {
        if (selected == null) {
            throw new DirectoryReadFailure("CONFIGURATION");
        }
        var snapshot = switch (selected.protocol()) {
            case FEISHU -> DirectorySnapshot.feishu(selected.groups(),
                    client.read(selected.appId(), settings.getAppSecret(), selected.groups()));
            case LDAP, AD -> ldap.read(selected.profile());
            case DINGTALK, WECOM -> workplace.read(selected.profile());
            case SCIM_2_0 -> throw disabled();
        };
        if (expectedScope != null && !expectedScope.equals(snapshot.scopeFingerprint())) {
            throw new DirectoryReadFailure("SCOPE_CHANGED");
        }
        return snapshot;
    }

    private DirectorySnapshot verify(Selection selected, String expectedScope) {
        try {
            return read(selected, expectedScope);
        } catch (DirectoryReadFailure failure) {
            throw new DomainBadRequestException("error.directory.reconciliation.upstream", failure.code());
        }
    }

    private Selection selection(DirectoryConnection connection, Source source) {
        var protocol = connection.getProtocol();
        String organization = connection.getOrganizationId();
        if (protocol == DirectoryConnectionProtocol.FEISHU) {
            if (!settings.allows(organization) || !source.appId().equals(settings.getAppId())) {
                return null;
            }
        } else if (!pull.allows(organization, protocol, source)) {
            return null;
        }
        return new Selection(source.profile(), protocol, source.appId(), source.groupId(), pull.getProfiles().get(source.profile()));
    }

    private DomainConflictException disabled() {
        return new DomainConflictException("error.directory.reconciliation.disabled");
    }

    private DomainConflictException stale() {
        return new DomainConflictException("error.directory.reconciliation.stale");
    }

    private FeishuDirectorySource response(DirectoryConnection connection, Source source) {
        return response(connection, source, source.memberCount());
    }

    private FeishuDirectorySource response(DirectoryConnection connection, Source source, Integer count) {
        String alert = source.alert();
        boolean available = selection(connection, source) != null;
        if (!available) {
            alert = "CONFIGURATION";
        } else if ("REVIEW".equals(alert) && !clock.instant().isBefore(source.lastReadAt().plus(PREVIEW_LIFETIME))) {
            alert = "STALE_PREVIEW";
        }
        return new FeishuDirectorySource(connection.getId(), source.groupId(), connection.getStatus(), connection.getProtocol(),
                available, source.intervalMinutes(), source.nextAt(), source.lastReadAt(), source.lastAppliedAt(),
                source.durationMs(), source.failures(), source.retryable(), alert, source.alertSince(), count);
    }

    private FeishuDirectoryRun view(Run run, Payload payload, boolean stale) {
        String name = payload.directory() != null ? payload.directory().groups().values().stream()
                .map(DirectorySnapshot.Group::name).sorted().collect(java.util.stream.Collectors.joining(", "))
                : payload.snapshot() == null ? null : payload.snapshot().groupName();
        return new FeishuDirectoryRun(run.id(), stale ? RunStatus.FAILED : RunStatus.valueOf(run.status()), run.createdAt(),
                name, payload.changes(), stale ? "STALE_PREVIEW" : payload.errorCode(), run.createdAt().plus(PREVIEW_LIFETIME),
                payload.originalMembers(), payload.removed(), payload.requiresRemovalReview(), payload.scheduled());
    }

    private void record(Scope scope, String actor, String action, String target, Integer changes) {
        var detail = mapper.createObjectNode().put("connectionId", scope.connectionId());
        if (actor == null) {
            detail.put("actorType", "DIRECTORY_SCHEDULE");
        }
        if (changes != null) {
            detail.put("changeCount", changes);
        }
        audit.recordOrganizationAdministration(actor, action, scope.organizationId(), target, requestIds.current(),
                detail.toString());
    }

    private String encode(Payload payload) {
        try {
            return mapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize directory reconciliation");
        }
    }

    private Payload decode(Run run) {
        try {
            return mapper.readValue(run.payload(), Payload.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot read directory reconciliation");
        }
    }

    private record Selection(String key, DirectoryConnectionProtocol protocol, String appId, String groups, Profile profile) {
        long revision() { return profile == null ? 0 : profile.revision(); }
    }
    private record ConnectionState(DirectoryConnection connection, long authority, Source source, Selection selected) {}
    private record Lease(ConnectionState before, long generation, long started) {}

    // 'snapshot' is read only for pre-V149 Feishu history. Only 'directory' carries evidence for approval.
    private record Payload(Snapshot snapshot, DirectorySnapshot directory, String localVersion,
                           List<FeishuDirectoryChange> changes, String errorCode, int originalMembers,
                           boolean requiresRemovalReview, boolean scheduled, long profileRevision) {
        int removed() {
            return (int) changes.stream().filter(change -> change.action() == Action.REMOVE).count();
        }
    }
}
