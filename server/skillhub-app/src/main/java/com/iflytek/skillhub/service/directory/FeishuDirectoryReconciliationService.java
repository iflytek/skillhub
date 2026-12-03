package com.iflytek.skillhub.service.directory;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_DIRECTORY_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_DIRECTORY_CONNECTIONS;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.FeishuDirectoryChange;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.FeishuDirectoryIndex;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.FeishuDirectoryRun;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.FeishuDirectorySource;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.RunStatus;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.service.directory.FeishuDirectoryClient.Failure;
import com.iflytek.skillhub.service.directory.FeishuDirectoryClient.Snapshot;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class FeishuDirectoryReconciliationService {

    private static final Duration PREVIEW_LIFETIME = Duration.ofMinutes(15);

    private final DirectoryConnectionRepository connections;
    private final DirectoryReconciliationRepository runs;
    private final DirectoryReconciliationFacts facts;
    private final FeishuDirectoryClient client;
    private final FeishuDirectoryProperties settings;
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
        List<FeishuDirectorySource> sources = runs.list(organization).stream()
                .map(source -> response(connection(new Scope(organization, source.connectionId()), false), source))
                .toList();
        return new FeishuDirectoryIndex(settings.allows(organization), sources);
    }

    public FeishuDirectorySource create(String organization, String actor, String groupId) {
        requireManager(organization, actor);
        requireUnconfigured(organization);
        String appId = settings.getAppId();
        readOrThrow(appId, groupId);
        return transactions.execute(ignored -> {
            requireManager(organization, actor);
            var org = organizations.findByIdForUpdate(organization)
                    .orElseThrow(() -> new DomainNotFoundException("error.organization.not-found"));
            if (org.getStatus() != OrganizationStatus.ACTIVE) {
                throw new DomainConflictException("error.organization.inactive");
            }
            requireUnconfigured(organization);
            DirectoryConnection connection = connections.save(
                    DirectoryConnection.createFeishu(organization, actor, clock.instant()));
            entityManager.flush();
            Scope scope = new Scope(organization, connection.getId());
            runs.insert(scope, appId, groupId);
            record(scope, actor, "FEISHU_DIRECTORY_CREATED", connection.getId(), null);
            return response(connection, source(scope));
        });
    }

    private void requireUnconfigured(String organization) {
        if (!runs.list(organization).isEmpty()) {
            throw new DomainConflictException("error.directory.reconciliation.configured");
        }
    }

    public FeishuDirectorySource test(Scope scope, String actor) {
        ConnectionState before = stateForRead(scope, actor, false);
        readOrThrow(before.source());
        return transactions.execute(ignored -> {
            requireManager(scope.organizationId(), actor);
            var current = lockedState(scope, before, false);
            return response(current.connection(), current.source());
        });
    }

    public FeishuDirectorySource activate(Scope scope, String actor) {
        ConnectionState before = stateForRead(scope, actor, false);
        readOrThrow(before.source());
        return transactions.execute(ignored -> {
            requireManager(scope.organizationId(), actor);
            ConnectionState current = lockedState(scope, before, false);
            current.connection().activate(clock.instant());
            record(scope, actor, "FEISHU_DIRECTORY_ACTIVATED", scope.connectionId(), null);
            return response(current.connection(), current.source());
        });
    }

    public FeishuDirectorySource suspend(Scope scope, String actor) {
        return transactions.execute(ignored -> {
            requireManager(scope.organizationId(), actor);
            DirectoryConnection connection = connection(scope, true);
            Source source = source(scope);
            requireApp(source);
            connection.suspend(clock.instant());
            record(scope, actor, "FEISHU_DIRECTORY_SUSPENDED", scope.connectionId(), null);
            return response(connection, source);
        });
    }

    public FeishuDirectoryRun preview(Scope scope, String actor) {
        ConnectionState before = stateForRead(scope, actor, true);
        Snapshot snapshot;
        try {
            snapshot = read(before.source());
        } catch (Failure failure) {
            return transactions.execute(ignored -> {
                requireManager(scope.organizationId(), actor);
                ConnectionState current = lockedState(scope, before, true);
                return createRun(scope, actor, current, RunStatus.FAILED,
                        new Payload(null, null, List.of(), failure.code()));
            });
        }
        return transactions.execute(ignored -> {
            requireManager(scope.organizationId(), actor);
            ConnectionState current = lockedState(scope, before, true);
            if (current.source().scopeFingerprint() != null
                    && !current.source().scopeFingerprint().equals(snapshot.scopeFingerprint())) {
                return createRun(scope, actor, current, RunStatus.FAILED,
                        new Payload(null, null, List.of(), "SCOPE_CHANGED"));
            }
            var local = facts.load(scope, current.source().groupId(), snapshot);
            var changes = facts.changes(scope, local, snapshot);
            return createRun(scope, actor, current, changes.isEmpty() ? RunStatus.NO_CHANGES : RunStatus.READY,
                    new Payload(snapshot, local.version(), changes, null));
        });
    }

    public List<FeishuDirectoryRun> history(Scope scope, String actor) {
        authorization.requireAllowed(scope.organizationId(), actor, VIEW_DIRECTORY_CONNECTIONS);
        DirectoryConnection connection = connection(scope, false);
        Source source = source(scope);
        var current = new ConnectionState(connection, source);
        return runs.listRuns(scope).stream().map(run -> {
            Payload payload = decode(run);
            if (RunStatus.READY.name().equals(run.status()) && !isCurrent(run, current)) {
                return new FeishuDirectoryRun(run.id(), RunStatus.FAILED, run.createdAt(),
                        payload.snapshot().groupName(), payload.changes(), "STALE_PREVIEW");
            }
            return view(run, payload);
        }).toList();
    }

    public FeishuDirectoryRun apply(Scope scope, String actor, String runId) {
        ConnectionState before = stateForRead(scope, actor, true);
        Run initial = run(scope, runId);
        Payload payload = decode(initial);
        if (RunStatus.APPLIED.name().equals(initial.status())) {
            return view(initial, payload);
        }
        requireCurrent(initial, before);

        // This read happens outside the database transaction. A changed source requires a new preview.
        if (!readOrThrow(before.source()).equals(payload.snapshot())) {
            throw stale();
        }

        return transactions.execute(ignored -> {
            requireManager(scope.organizationId(), actor);
            DirectoryConnection connection = connection(scope, true);
            Source source = source(scope);
            requireApp(source);
            requireActive(connection);
            Run fresh = run(scope, runId);
            if (RunStatus.APPLIED.name().equals(fresh.status())) {
                return view(fresh, payload);
            }
            requireCurrent(fresh, new ConnectionState(connection, source));
            var local = facts.load(scope, source.groupId(), payload.snapshot());
            if (!local.version().equals(payload.localVersion())) {
                throw stale();
            }
            facts.apply(scope, source.groupId(), local, payload.snapshot(), clock.instant());
            runs.advance(scope, payload.snapshot().scopeFingerprint());
            runs.markApplied(scope, runId);
            record(scope, actor, "FEISHU_DIRECTORY_APPLIED", runId, payload.changes().size());
            return view(run(scope, runId), payload);
        });
    }

    private ConnectionState stateForRead(Scope scope, String actor, boolean active) {
        requireManager(scope.organizationId(), actor);
        DirectoryConnection connection = connection(scope, false);
        Source source = source(scope);
        requireApp(source);
        if (active) {
            requireActive(connection);
        }
        return new ConnectionState(connection, source);
    }

    private ConnectionState lockedState(Scope scope, ConnectionState before, boolean active) {
        DirectoryConnection current = connection(scope, true);
        Source source = source(scope);
        requireApp(source);
        if (active) {
            requireActive(current);
        }
        if (current.getAuthorityVersion() != before.connection().getAuthorityVersion()
                || source.revision() != before.source().revision()) {
            throw stale();
        }
        return new ConnectionState(current, source);
    }

    private void requireCurrent(Run run, ConnectionState state) {
        if (!isCurrent(run, state)) {
            throw stale();
        }
    }

    private boolean isCurrent(Run run, ConnectionState state) {
        return RunStatus.READY.name().equals(run.status())
                && state.connection().getStatus() == DirectoryConnectionStatus.ACTIVE
                && settings.allows(state.connection().getOrganizationId())
                && state.source().appId().equals(settings.getAppId())
                && run.authorityVersion() == state.connection().getAuthorityVersion()
                && run.sourceRevision() == state.source().revision()
                && clock.instant().isBefore(run.createdAt().plus(PREVIEW_LIFETIME));
    }

    private void requireManager(String organization, String actor) {
        authorization.requireAllowed(organization, actor, MANAGE_DIRECTORY_CONNECTIONS);
        if (!settings.allows(organization)) {
            throw new DomainConflictException("error.directory.reconciliation.disabled");
        }
    }

    private void requireActive(DirectoryConnection connection) {
        if (connection.getStatus() != DirectoryConnectionStatus.ACTIVE) {
            throw new DomainConflictException("error.directory.connection.inactive");
        }
    }

    private void requireApp(Source source) {
        if (!source.appId().equals(settings.getAppId())) {
            throw new DomainConflictException("error.directory.reconciliation.disabled");
        }
    }

    private DirectoryConnection connection(Scope scope, boolean lock) {
        var found = lock ? connections.findByOrganizationIdAndIdForUpdate(scope.organizationId(), scope.connectionId())
                : connections.findByOrganizationIdAndId(scope.organizationId(), scope.connectionId());
        return found.filter(connection -> connection.getProtocol() == DirectoryConnectionProtocol.FEISHU)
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

    private Snapshot read(Source source) {
        return client.read(source.appId(), settings.getAppSecret(), source.groupId());
    }

    private Snapshot readOrThrow(Source source) {
        return readOrThrow(source.appId(), source.groupId());
    }

    private Snapshot readOrThrow(String appId, String groupId) {
        try {
            return client.read(appId, settings.getAppSecret(), groupId);
        } catch (Failure failure) {
            throw new DomainBadRequestException("error.directory.reconciliation.upstream", failure.code());
        }
    }

    private DomainConflictException stale() {
        return new DomainConflictException("error.directory.reconciliation.stale");
    }

    private FeishuDirectorySource response(DirectoryConnection connection, Source source) {
        return new FeishuDirectorySource(connection.getId(), source.groupId(), connection.getStatus());
    }

    private FeishuDirectoryRun createRun(Scope scope, String actor, ConnectionState current,
                                         RunStatus status, Payload payload) {
        Run run = new Run(UUID.randomUUID().toString(), status.name(), current.connection().getAuthorityVersion(),
                current.source().revision(), clock.instant(), encode(payload));
        runs.insertRun(scope, run);
        record(scope, actor, "FEISHU_DIRECTORY_" + status.name(), run.id(), payload.changes().size());
        return view(run, payload);
    }

    private FeishuDirectoryRun view(Run run, Payload payload) {
        return new FeishuDirectoryRun(run.id(), RunStatus.valueOf(run.status()), run.createdAt(),
                payload.snapshot() == null ? null : payload.snapshot().groupName(), payload.changes(),
                payload.errorCode());
    }

    private void record(Scope scope, String actor, String action, String target, Integer changes) {
        var detail = mapper.createObjectNode().put("connectionId", scope.connectionId());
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

    private record ConnectionState(DirectoryConnection connection, Source source) {}
    private record Payload(Snapshot snapshot, String localVersion, List<FeishuDirectoryChange> changes, String errorCode) {}
}
