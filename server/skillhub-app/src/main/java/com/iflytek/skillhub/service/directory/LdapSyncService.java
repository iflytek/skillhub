package com.iflytek.skillhub.service.directory;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.*;
import static com.iflytek.skillhub.service.directory.LdapSyncProfiles.invalid;
import static com.iflytek.skillhub.service.directory.LdapSyncStore.conflict;

import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Snapshot;
import com.iflytek.skillhub.auth.connection.secret.DirectorySecretEnvelope;
import com.iflytek.skillhub.config.LdapSyncProperties;
import com.iflytek.skillhub.config.LdapSyncProperties.Approval;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.*;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.LdapSyncDtos.*;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.service.directory.LdapSyncStore.State;
import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class LdapSyncService {
    private final LdapSyncStore store;
    private final LdapSyncProfiles profiles;
    private final LdapSyncProperties settings;
    private final DirectoryConnectionRepository connections;
    private final OrganizationRepository organizations;
    private final OrganizationAuthorizationService authorization;
    private final OrganizationAuthorizationPolicy policy;
    private final LdapSyncReader reader;
    private final DirectorySecretEnvelope secrets;
    private final LdapSyncFacts facts;
    private final AuditLogService audit;
    private final RequestIdAccessor requests;
    private final EntityManager entities;
    private final Clock clock;
    private final TransactionTemplate tx;

    public LdapSyncService(LdapSyncStore store, LdapSyncProfiles profiles, LdapSyncProperties settings,
            DirectoryConnectionRepository connections, OrganizationRepository organizations,
            OrganizationAuthorizationService authorization, OrganizationAuthorizationPolicy policy,
            LdapSyncReader reader, DirectorySecretEnvelope secrets, LdapSyncFacts facts,
            AuditLogService audit, RequestIdAccessor requests, EntityManager entities,
            Clock clock, PlatformTransactionManager transactions) {
        this.store = store;
        this.profiles = profiles;
        this.settings = settings;
        this.connections = connections;
        this.organizations = organizations;
        this.authorization = authorization;
        this.policy = policy;
        this.reader = reader;
        this.secrets = secrets;
        this.facts = facts;
        this.audit = audit;
        this.requests = requests;
        this.entities = entities;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
    }

    public Index index(String org, String actor) {
        var roles = authorization.requireAllowed(org, actor, VIEW_DIRECTORY_CONNECTIONS);
        boolean manager = policy.isAllowed(roles, MANAGE_DIRECTORY_CONNECTIONS);
        var templates = profiles.templates(org);
        var sources = connections.findByOrganizationId(org).stream()
                .filter(c -> c.getProtocol() == DirectoryConnectionProtocol.LDAP)
                .map(c -> view(c, manager, null)).toList();
        return new Index(!templates.isEmpty(), manager ? templates : List.of(), sources, manager,
                policy.isAllowed(roles, ROTATE_DIRECTORY_SECRETS), policy.isAllowed(roles, MANAGE_MEMBERS),
                policy.isAllowed(roles, MANAGE_LOGIN_CONNECTIONS), settings.minIntervalMinutes());
    }

    public Source create(String org, String actor, Config config) {
        return tx.execute(status -> {
            lockOrganization(org);
            authorization.requireAllowed(org, actor, MANAGE_DIRECTORY_CONNECTIONS);
            Approval a = profiles.approved(org, config.template());
            if (a == null) throw invalid();
            profiles.resolve(a, config);
            var c = connections.save(DirectoryConnection.createLdap(org, actor, clock.instant()));
            entities.flush();
            Scope scope = new Scope(org, c.getId());
            int inserted = store.query(scope, """
                    INSERT INTO ldap_sync_source(organization_id,connection_id,authority,subject_type,
                        login_connection_id,config,identity_hash)
                    VALUES(:org,:id,:authority,:type,:pair,CAST(:config AS jsonb),:identity)
                    ON CONFLICT (organization_id,authority) DO NOTHING
                    """).param("authority", a.authority()).param("type", a.type().subjectType().value())
                    .param("pair", a.loginConnectionId()).param("config", store.encode(config))
                    .param("identity", profiles.identity(a)).update();
            if (inserted != 1) throw conflict();
            record(scope, actor, "CREATED", scope.connectionId(), 0);
            return view(c, true, null);
        });
    }

    private void lockOrganization(String org) {
        if (organizations.findByIdForWrite(org).filter(o -> o.getStatus() == OrganizationStatus.ACTIVE).isEmpty()) {
            throw conflict();
        }
    }

    DirectoryConnection connection(Scope scope, boolean lock) {
        var result = lock ? connections.findByOrganizationIdAndIdForUpdate(scope.organizationId(), scope.connectionId())
                : connections.findByOrganizationIdAndId(scope.organizationId(), scope.connectionId());
        return result.filter(c -> c.getProtocol() == DirectoryConnectionProtocol.LDAP)
                .orElseThrow(() -> new DomainNotFoundException("error.directory.connection.not-found"));
    }

    DirectoryConnection lock(Scope scope, String actor, OrganizationAdministrativeAction action) {
        lockOrganization(scope.organizationId());
        if (actor != null) authorization.requireAllowed(scope.organizationId(), actor, action);
        return connection(scope, true);
    }

    private State current(Scope scope, long version) {
        State s = store.state(scope);
        if (s.version() != version) throw conflict();
        return s;
    }

    Approval approval(State s) {
        var a = profiles.approved(s.scope().organizationId(), s.config().template());
        if (a == null || !profiles.identity(a).equals(s.identity())) throw conflict();
        return a;
    }

    String fingerprint(State s, Approval a) {
        return profiles.digest(List.of(a, s.config(), s.secretVersion()));
    }

    String scopeFingerprint(State s, Approval a) {
        // Rechecking a renamed source or a rotated password does not change the reader or search scope.
        Config c = s.config();
        return profiles.digest(java.util.Arrays.asList(a.authority(), a.url(), a.type(), a.revision(),
                a.baseDn(), a.groupBaseDn(), a.userClass(), a.groupClass(), c.baseDn(), c.bindDn(),
                c.loginAttribute(), c.groupBaseDn(), c.memberAttribute()));
    }

    private boolean verified(State s, Approval a) {
        return a != null && profiles.identity(a).equals(s.identity()) && fingerprint(s,a).equals(s.verified());
    }

    State active(DirectoryConnection c) {
        State s = store.state(new Scope(c.getOrganizationId(), c.getId()));
        if (c.getStatus() != DirectoryConnectionStatus.ACTIVE || !verified(s, approval(s))) throw conflict();
        return s;
    }

    private Source view(DirectoryConnection c, boolean manager, String sample) {
        State s = store.state(new Scope(c.getOrganizationId(), c.getId()));
        Config cfg = s.config();
        Approval a = profiles.approved(c.getOrganizationId(), cfg.template());
        boolean verified = verified(s, a);
        if (!manager) cfg = new Config(cfg.template(), cfg.name(), "", "", "", "", null, null, null, null, null);
        return new Source(c.getId(), cfg, c.getStatus().name(), s.version(), s.envelope() != null, verified,
                a == null ? "DISABLED" : s.diagnostic(), sample, verified && a.disableAttribute() != null,
                s.interval(), s.auto(), s.next(), s.lastRead(), s.lastApplied(),
                manager && verified && c.getStatus() == DirectoryConnectionStatus.ACTIVE ? profiles.pair(a) : null,
                s.checks(), requests.current());
    }

    private State editable(Scope scope, DirectoryConnection c, long version) {
        if (c.getStatus() == DirectoryConnectionStatus.ACTIVE) throw conflict();
        var state = current(scope, version);
        approval(state);
        return state;
    }

    private static final String RESET = "version=version+1,verified_hash=NULL,checks='{}',diagnostic=NULL,"
            + "auto_suspend=false,approved_by=NULL,interval_minutes=0,next_run=NULL";

    public Source configure(Scope scope, String actor, long version, Config config) {
        return tx.execute(status -> {
            var c = lock(scope, actor, MANAGE_DIRECTORY_CONNECTIONS);
            var s = editable(scope, c, version);
            if (!s.config().template().equals(config.template())) throw invalid();
            var profile = profiles.resolve(approval(s), config);
            if (!profile.groups() && s.config().groupBaseDn() != null && !s.config().groupBaseDn().isBlank()
                    && (s.baseline() != null || s.verified() != null)) throw invalid();
            boolean sameBind = config.bindDn().equals(s.config().bindDn());
            store.update(scope, RESET + ", config=CAST(:config AS jsonb)" + (sameBind ? "" : ", envelope=NULL"))
                    .param("config", store.encode(config)).update();
            record(scope, actor, "CONFIGURED", c.getId(), 0);
            return view(c, true, null);
        });
    }

    public Source rotate(Scope scope, String actor, long version, Secret secret) {
        return tx.execute(status -> {
            var c = lock(scope, actor, ROTATE_DIRECTORY_SECRETS);
            var s = editable(scope, c, version);
            var sealed = secrets.seal(scope.organizationId(), c.getId(), s.secretVersion()+1, secret.password());
            store.update(scope, RESET + ",secret_version = 1 + secret_version,envelope=CAST(:sealed AS jsonb)")
                    .param("sealed", store.encode(sealed)).update();
            record(scope, actor, "ROTATED", c.getId(), 0);
            return view(c, policy.isAllowed(authorization.requireAllowed(scope.organizationId(), actor,
                    VIEW_DIRECTORY_CONNECTIONS), MANAGE_DIRECTORY_CONNECTIONS), null);
        });
    }

    private String password(State s) {
        if (s.envelope() == null) throw conflict();
        return secrets.open(s.scope().organizationId(), s.scope().connectionId(), s.secretVersion(), s.envelope());
    }

    Snapshot read(State s) {
        return reader.read(profiles.resolve(approval(s), s.config()), password(s));
    }

    public Source check(Scope scope, String actor, long version, Check request) {
        authorization.requireAllowed(scope.organizationId(), actor, MANAGE_DIRECTORY_CONNECTIONS);
        var s = editable(scope, connection(scope, false), version);
        var a = approval(s);
        var profile = profiles.resolve(a, s.config());
        String hash = fingerprint(s, a);
        Map<String, String> checks = new LinkedHashMap<>();
        for (String key : List.of("CONNECTION", "IDENTITY", "PEOPLE", "GROUPS", "DISABLE")) checks.put(key,"UNCHECKED");
        String sample = null;
        String diagnostic = null;
        try {
            String password = password(s);
            var identity = request.loginName().isBlank() ? null : reader.lookup(profile, password, request.loginName());
            if (identity != null) {
                checks.put("CONNECTION", "PASSED");
                checks.put("IDENTITY", "PASSED");
                sample = identity.displayName();
            } else {
                checks.put("IDENTITY", "UNVERIFIED");
            }
            var snapshot = reader.read(profile, password);
            checks.put("CONNECTION", "PASSED");
            checks.put("PEOPLE", "PASSED");
            if (profile.groups()) {
                checks.put("GROUPS", snapshot.groups().isEmpty() ? "UNCHECKED" : "PASSED");
                if (snapshot.groups().isEmpty()) diagnostic = "GROUPS";
            }
            if (identity == null) {
                diagnostic = snapshot.people().isEmpty() ? "EMPTY_SCOPE" : "LOGIN_REQUIRED";
            } else if (snapshot.people().stream().noneMatch(p -> identity.subject().equals(p.id()))) {
                checks.put("IDENTITY", "FAILED");
                diagnostic = "IDENTITY";
            }
            if (!profile.supportsDisable()) checks.put("DISABLE", "UNSUPPORTED");
            else if (!snapshot.people().isEmpty()) checks.put("DISABLE", "PASSED");
        } catch (LdapDirectoryException e) {
            diagnostic = e.diagnosticCode();
            boolean lookup = List.of("LDAP_NOT_FOUND", "LDAP_MULTIPLE", "LDAP_INVALID_SUBJECT", "LDAP_INVALID_USER")
                    .contains(diagnostic);
            checks.put("CONNECTION", lookup ? "PASSED" : "FAILED");
            if (lookup) checks.put("IDENTITY", "FAILED");
        } catch (LdapSyncReader.ReadFailure e) {
            diagnostic = e.code();
            if (e.groups()) checks.put("PEOPLE", "PASSED");
            String stage = e.groups() ? "GROUPS" : "UNCHECKED".equals(checks.get("IDENTITY")) ? "IDENTITY" : "PEOPLE";
            checks.put(stage, "PAGING".equals(diagnostic) ? "UNSUPPORTED" : "FAILED");
        }
        String result = diagnostic;
        String display = sample;
        return tx.execute(status -> {
            var c = lock(scope, actor, MANAGE_DIRECTORY_CONNECTIONS);
            var locked = editable(scope, c, version);
            if (!hash.equals(fingerprint(locked, approval(locked)))) throw conflict();
            store.update(scope, "version=version+1,verified_hash=:hash,diagnostic=:diag,checks=CAST(:checks AS jsonb),"
                    + "login_connection_id=:pair").param("pair", a.loginConnectionId())
                    .param("hash", result == null ? hash : null).param("diag", result)
                    .param("checks", store.encode(checks)).update();
            record(scope, actor, result == null ? "CHECKED" : "CHECK_REJECTED", c.getId(), 0);
            return view(c, true, display);
        });
    }

    public Source activate(Scope scope, String actor, long version) {
        return tx.execute(status -> {
            var c = lock(scope, actor, MANAGE_DIRECTORY_CONNECTIONS);
            var s = editable(scope, c, version);
            if (!verified(s, approval(s))) throw conflict();
            c.activate(clock.instant());
            store.update(scope, "version=version+1").update();
            record(scope, actor, "ACTIVATED", c.getId(), 0);
            return view(c, true, null);
        });
    }

    public Source suspend(Scope scope, String actor, long version) {
        return tx.execute(status -> {
            var c = lock(scope, actor, MANAGE_DIRECTORY_CONNECTIONS);
            current(scope, version);
            c.suspend(clock.instant());
            store.update(scope, RESET + ",lease_until=NULL,generation=generation+1").update();
            invalidatePreviews(scope);
            record(scope, actor, "SUSPENDED", c.getId(), 0);
            return view(c, true, null);
        });
    }

    void invalidatePreviews(Scope scope) {
        store.query(scope, """
                UPDATE ldap_sync_run SET status='STALE',changes='[]',diagnostic='STALE'
                WHERE organization_id=:org AND connection_id=:id AND status IN ('READY','SCOPE_CHANGED','RUNNING')
                """).update();
    }

    public Source schedule(Scope scope, String actor, long version, Schedule request) {
        return tx.execute(status -> {
            var c = lock(scope, actor, MANAGE_DIRECTORY_CONNECTIONS);
            var s = active(c);
            if (version != s.version()) throw conflict();
            int minutes = request.intervalMinutes();
            if (minutes != 0 && (minutes < settings.minIntervalMinutes() || minutes > 525600)) throw invalid();
            if (request.autoSuspend()) {
                authorization.requireAllowed(scope.organizationId(), actor, MANAGE_MEMBERS);
                if (approval(s).disableAttribute() == null) throw invalid();
            }
            store.update(scope, """
                    version=version+1,interval_minutes=:minutes,auto_suspend=:auto,approved_by=:actor,
                    next_run=:next,lease_until=NULL,generation=generation+1
                    """).param("minutes", minutes).param("auto", request.autoSuspend()).param("actor", actor)
                    .param("next", minutes == 0 ? null : Timestamp.from(clock.instant().plus(minutes, ChronoUnit.MINUTES)))
                    .update();
            invalidatePreviews(scope);
            record(scope, actor, request.autoSuspend() ? "AUTO_ENABLED" : "SCHEDULED", c.getId(), minutes);
            return view(c, true, null);
        });
    }

    Context context(State s) {
        var a = approval(s);
        return new Context(s.scope().organizationId(), s.scope().connectionId(), profiles.pair(a), a.authority(),
                a.type().subjectType().value(), s.version());
    }

    public Context context(String org, String id, String actor) {
        authorization.requireAllowed(org, actor, VIEW_DIRECTORY_CONNECTIONS);
        authorization.requireAllowed(org, actor, MANAGE_LOGIN_CONNECTIONS);
        Context context = context(active(connection(new Scope(org, id), false)));
        if (context.loginConnectionId() == null) throw conflict();
        return context;
    }

    public boolean groupsEnabled(String org, String id) {
        var state = store.state(new Scope(org, id));
        var a = profiles.approved(org, state.config().template());
        return verified(state, a) && state.config().groupBaseDn() != null && !state.config().groupBaseDn().isBlank();
    }

    public boolean paired(String org, String id, String loginConnectionId) {
        var state = store.state(new Scope(org, id));
        var a = settings.profiles().get(state.config().template());
        return a != null && org.equals(a.organizationId()) && profiles.identity(a).equals(state.identity())
                && loginConnectionId != null && loginConnectionId.equals(profiles.pair(a));
    }

    public Snapshot readForBatch(Context context) {
        var state = active(connection(context.scope(), false));
        if (!context.equals(context(state))) throw conflict();
        try {
            return read(state);
        } catch (LdapDirectoryException | LdapSyncReader.ReadFailure failure) {
            throw conflict();
        }
    }

    public List<Candidate> candidates(Scope scope, String actor) {
        return facts.candidates(context(scope.organizationId(), scope.connectionId(), actor));
    }

    public List<Employee> employees(Scope scope, String actor) {
        authorization.requireAllowed(scope.organizationId(), actor, MANAGE_DIRECTORY_CONNECTIONS);
        return facts.employees(context(store.state(scope)));
    }

    public List<Employee> unlink(Scope scope, String actor, long version, Unlink request) {
        return tx.execute(status -> {
            lock(scope, actor, MANAGE_DIRECTORY_CONNECTIONS);
            Context context = context(current(scope, version));
            facts.unlink(context, request.membershipId(), request.referenceVersion(), actor);
            record(scope, actor, "UNLINKED", request.membershipId(), 1);
            return facts.employees(context);
        });
    }

    public Source approveScope(Scope scope, String actor, long version, com.iflytek.skillhub.dto.LdapSyncDtos.Approval request) {
        return tx.execute(status -> {
            var c = lock(scope, actor, MANAGE_DIRECTORY_CONNECTIONS);
            State s = active(c);
            var run = store.run(scope, request.runId(), clock.instant());
            if (s.version() != version || run.view().version() != version || run.generation() != s.generation()
                    || !"SCOPE_CHANGED".equals(run.view().status())) throw conflict();
            store.update(scope, "version=version+1,baseline=:hash,people_count=:people,group_count=:groups")
                    .param("hash", run.fingerprint()).param("people", run.people()).param("groups", run.groups()).update();
            invalidatePreviews(scope);
            record(scope, actor, "SCOPE_APPROVED", request.runId(), 0);
            return view(c, true, null);
        });
    }

    void record(Scope scope, String actor, String action, String target, int count) {
        audit.recordOrganizationAdministration(actor, "LDAP_DIRECTORY_" + action, scope.organizationId(), target,
                requests.current(), store.encode(Map.of("connectionId", scope.connectionId(), "count", count)));
    }
}
