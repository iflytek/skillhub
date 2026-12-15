package com.iflytek.skillhub.service.directory;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.*;
import static com.iflytek.skillhub.service.directory.LdapSyncProfiles.invalid;
import static com.iflytek.skillhub.service.directory.LdapSyncStore.conflict;

import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.ReadFailure;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Snapshot;
import com.iflytek.skillhub.config.LdapSyncProperties;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationPolicy;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.dto.LdapSyncDtos.*;
import com.iflytek.skillhub.service.directory.LdapSyncStore.Saved;
import com.iflytek.skillhub.service.directory.LdapSyncStore.State;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Network reads are outside the transactions that acquire and consume the source lease. */
@Service
public class LdapSyncRuns {
    private static final Logger LOG = LoggerFactory.getLogger(LdapSyncRuns.class);
    private static final Set<String> PROTECTED = Set.of("MISSING", "SUSPEND", "RESTORE");
    private final LdapSyncStore store;
    private final LdapSyncProperties settings;
    private final LdapSyncProfiles profiles;
    private final LdapSyncService sources;
    private final LdapSyncFacts facts;
    private final OrganizationAuthorizationService auth;
    private final OrganizationAuthorizationPolicy policy;
    private final Clock clock;
    private final TransactionTemplate tx;

    public LdapSyncRuns(LdapSyncStore store, LdapSyncProperties settings, LdapSyncProfiles profiles,
            LdapSyncService sources, LdapSyncFacts facts, OrganizationAuthorizationService auth,
            OrganizationAuthorizationPolicy policy, Clock clock, PlatformTransactionManager manager) {
        this.store = store;
        this.settings = settings;
        this.profiles = profiles;
        this.sources = sources;
        this.facts = facts;
        this.auth = auth;
        this.policy = policy;
        this.clock = clock;
        this.tx = new TransactionTemplate(manager);
    }

    private record Ticket(State state, String id, String actor) {
        Scope scope() { return state.scope(); }
    }

    public List<Run> history(Scope scope, String actor) {
        var roles = auth.requireAllowed(scope.organizationId(), actor, VIEW_DIRECTORY_CONNECTIONS);
        sources.connection(scope, false);
        return store.history(scope, policy.isAllowed(roles, MANAGE_DIRECTORY_CONNECTIONS), clock.instant());
    }

    @Scheduled(fixedDelayString = "${skillhub.identity.ldap-sync.poll-ms:30000}", initialDelay = 30000)
    public void scheduled() {
        store.expire(clock.instant());
        if (!settings.enabled()) return;
        for (var pair : store.pairs()) {
            var approval = settings.profiles().get(pair.template());
            if (approval == null || !pair.scope().organizationId().equals(approval.organizationId())
                    || !profiles.identity(approval).equals(pair.identity())) {
                tx.executeWithoutResult(status -> {
                    sources.connection(pair.scope(), true);
                    store.query(pair.scope(), """
                            UPDATE ldap_sync_source SET login_connection_id=NULL,version=version+1,verified_hash=NULL,
                                auto_suspend=false,next_run=NULL,lease_until=NULL
                            WHERE organization_id=:org AND connection_id=:id AND login_connection_id=:login
                            """).param("login", pair.login()).update();
                    sources.invalidatePreviews(pair.scope());
                    sources.record(pair.scope(), null, "PAIR_REMOVED", pair.scope().connectionId(), 0);
                });
            }
        }
        for (Scope scope : store.due(clock.instant())) {
            try {
                preview(scope, null);
            } catch (DomainConflictException changed) {
                LOG.debug("LDAP directory run skipped after source change or concurrent acquisition");
            } catch (RuntimeException failure) {
                LOG.error("LDAP directory scheduler failed: {}", failure.getClass().getSimpleName());
            }
        }
    }

    private Ticket acquire(Scope scope, String actor) {
        var s = sources.active(sources.lock(scope, actor, MANAGE_DIRECTORY_CONNECTIONS));
        Instant now = clock.instant();
        boolean due = s.next() != null && !s.next().isAfter(now);
        if ((actor == null && !due) || (s.lease() != null && now.isBefore(s.lease()))) throw conflict();
        sources.invalidatePreviews(scope);
        String id = UUID.randomUUID().toString();
        Instant next = due ? now.plus(s.interval(), ChronoUnit.MINUTES) : s.next();
        Timestamp lease = Timestamp.from(now.plusSeconds(settings.leaseSeconds()));
        store.update(scope, "generation=generation+1,lease_until=:lease,next_run=:next")
                .param("lease", lease)
                .param("next", next == null ? null : Timestamp.from(next)).update();
        store.query(scope, """
                INSERT INTO ldap_sync_run(organization_id,connection_id,id,generation,version,status,trigger_kind,
                    actor,scheduled_at,created_at,expires_at,scope_summary)
                VALUES(:org,:id,:run,:generation,:version,'RUNNING',:kind,:actor,:scheduled,:now,:expires,:summary)
                """).param("run", id).param("generation", s.generation()+1).param("version", s.version())
                .param("kind", actor == null ? "SCHEDULED" : "MANUAL").param("actor", actor == null ? "SYSTEM" : actor)
                .param("scheduled", due ? Timestamp.from(s.next()) : null).param("now", Timestamp.from(now))
                .param("expires", lease).param("summary", summary(s)).update();
        store.query(scope, """
                DELETE FROM ldap_sync_run WHERE organization_id=:org AND connection_id=:id AND generation <= (
                    SELECT generation FROM ldap_sync_run WHERE organization_id=:org AND connection_id=:id
                    ORDER BY generation DESC OFFSET 100 LIMIT 1)
                """).update();
        return new Ticket(store.state(scope), id, actor);
    }

    private String summary(State s) {
        String groups = s.config().groupBaseDn();
        return s.config().baseDn() + (groups == null || groups.isBlank() ? "" : " / " + groups);
    }

    private State locked(Ticket ticket) {
        var c = sources.lock(ticket.scope(), ticket.actor(), MANAGE_DIRECTORY_CONNECTIONS);
        var current = sources.active(c);
        if (current.version() != ticket.state().version() || current.generation() != ticket.state().generation()
                || current.lease() == null || !clock.instant().isBefore(current.lease())) throw conflict();
        return current;
    }

    private record Observation(Snapshot snapshot, boolean scopeChanged) {}

    private static boolean emptied(int people, int groups, Snapshot snapshot) {
        return (people > 0 && snapshot.people().isEmpty()) || (groups > 0 && snapshot.groups().isEmpty());
    }

    private Observation observe(Ticket ticket, String fingerprint) {
        State s = ticket.state();
        Snapshot first = sources.read(s);
        if (s.baseline() != null && (!s.baseline().equals(fingerprint) || emptied(s.people(), s.groups(), first))) {
            return new Observation(first, true);
        }
        if (!s.auto() || first.people().stream().noneMatch(p -> p.disabled())) return new Observation(first, false);
        var context = sources.context(s);
        Plan initial = facts.plan(context, first);
        if (initial.changes().stream().noneMatch(c -> "SUSPEND".equals(c.action()))) return new Observation(first, false);

        Snapshot reviewed = sources.read(s);
        if (emptied(first.people().size(), first.groups().size(), reviewed)) return new Observation(reviewed, true);
        // Commit only suspensions confirmed by both reads. Preview all other changes from the latest read.
        tx.executeWithoutResult(status -> {
            State current = locked(ticket);
            if (!context.equals(sources.context(current))) return;
            int count = facts.autoSuspend(context, reviewed, initial, ticket.actor());
            if (count > 0) {
                var now = Timestamp.from(clock.instant());
                store.updateRun(ticket.scope(), ticket.id(), "auto_suspended=:count,auto_applied_at=:now")
                        .param("count", count).param("now", now).update();
                store.update(ticket.scope(), "last_applied=:now").param("now", now).update();
                sources.record(ticket.scope(), ticket.actor(), "AUTO_SUSPENDED", ticket.id(), count);
            }
        });
        return new Observation(reviewed, false);
    }

    public Run preview(Scope scope, String actor) {
        Ticket ticket = tx.execute(status -> acquire(scope, actor));
        State s = ticket.state();
        try {
            String fingerprint = sources.scopeFingerprint(s, sources.approval(s));
            var observation = observe(ticket, fingerprint);
            Snapshot snapshot = observation.snapshot();
            boolean changed = observation.scopeChanged();
            String digest = profiles.digest(snapshot);
            return tx.execute(status -> {
                var current = locked(ticket);
                var plan = changed ? new Plan(null, List.of()) : facts.plan(sources.context(current), snapshot);
                String result = changed ? "SCOPE_CHANGED" : plan.changes().isEmpty() ? "NO_CHANGES" : "READY";
                int people = snapshot.people().size();
                int groups = snapshot.groups().size();
                Instant now = clock.instant();
                if (!changed) {
                    store.update(scope, "baseline=:hash,people_count=:people,group_count=:groups")
                            .param("hash", fingerprint).param("people", people).param("groups", groups).update();
                }
                store.update(scope, "last_read=:now,lease_until=NULL").param("now", Timestamp.from(now)).update();
                String description = summary(s) + " · " + (s.people() == null ? "" : s.people()+"/"+s.groups()+" → ")
                        + people + "/" + groups;
                store.updateRun(scope, ticket.id(), """
                        status=:status,diagnostic=:diagnostic,snapshot_hash=:digest,local_version=:local,
                        fingerprint=:hash,people_count=:people,group_count=:groups,changes=CAST(:changes AS jsonb),
                        total_changes=:total,skipped_nested=:nested,excluded=:excluded,expires_at=:expires,
                        scope_summary=:summary
                        """).param("status", result).param("diagnostic", changed ? result : null)
                        .param("digest", digest).param("local", plan.localVersion()).param("hash", fingerprint)
                        .param("people", people).param("groups", groups).param("changes", store.encode(plan.changes()))
                        .param("total", plan.changes().size()).param("nested", snapshot.skippedNested())
                        .param("excluded", snapshot.excluded()).param("expires", Timestamp.from(now.plusSeconds(900)))
                        .param("summary", description).update();
                sources.record(scope, actor, result, ticket.id(), plan.changes().size());
                return store.run(scope, ticket.id(), now).view();
            });
        } catch (ReadFailure e) {
            return fail(ticket, "RUNNING", e.code());
        } catch (LdapDirectoryException e) {
            return fail(ticket, "RUNNING", e.diagnosticCode());
        } catch (RuntimeException failure) {
            fail(ticket, "RUNNING", failure instanceof DomainConflictException ? "STALE" : "WRITE_FAILED");
            throw failure;
        }
    }

    private Run fail(Ticket ticket, String expected, String diagnostic) {
        return tx.execute(status -> {
            Scope scope = ticket.scope();
            sources.connection(scope, true);
            State s = store.state(scope);
            var saved = store.run(scope, ticket.id(), clock.instant());
            if (s.generation() != ticket.state().generation() || !expected.equals(saved.view().status())) {
                throw conflict();
            }
            if ("RUNNING".equals(expected)) store.update(scope, "lease_until=NULL").update();
            store.updateRun(scope, ticket.id(), "status=:result,diagnostic=:code,changes='[]'")
                    .param("result", "STALE".equals(diagnostic) ? "STALE" : "FAILED").param("code", diagnostic).update();
            sources.record(scope, ticket.actor(), "RUN_FAILED", ticket.id(), 0);
            return store.run(scope, ticket.id(), clock.instant()).view();
        });
    }

    private boolean applied(Saved saved, State state, Set<String> selected, String actor) {
        var run = saved.view();
        if ("APPLIED".equals(run.status())) {
            if (!Set.copyOf(run.selected()).equals(selected)) throw conflict();
            return true;
        }
        if (!"READY".equals(run.status()) || saved.generation() != state.generation()
                || state.version() != run.version() || !saved.fingerprint().equals(state.baseline())) throw conflict();
        int matched = 0;
        for (Change change : run.changes()) {
            if (!selected.contains(change.id())) continue;
            if (!change.selectable() || !selected.containsAll(change.requires())) throw invalid();
            if (PROTECTED.contains(change.action())) auth.requireAllowed(state.scope().organizationId(), actor, MANAGE_MEMBERS);
            matched++;
        }
        if (matched == 0 || matched != selected.size()) throw invalid();
        return false;
    }

    public Run apply(Scope scope, String actor, String id, Selection selection) {
        auth.requireAllowed(scope.organizationId(), actor, MANAGE_DIRECTORY_CONNECTIONS);
        var selected = Set.copyOf(selection.selected());
        var s = store.state(scope);
        var saved = store.run(scope, id, clock.instant());
        if (applied(saved, s, selected, actor)) return saved.view();
        State before = sources.active(sources.connection(scope, false));
        if (before.version() != s.version() || before.generation() != s.generation()) throw conflict();
        Ticket ticket = new Ticket(s, id, actor);
        try {
            Snapshot snapshot = sources.read(s);
            if (!profiles.digest(snapshot).equals(saved.snapshot())) throw conflict();
            return tx.execute(status -> {
                var c = sources.lock(scope, actor, MANAGE_DIRECTORY_CONNECTIONS);
                var locked = store.run(scope, id, clock.instant());
                State state = sources.active(c);
                if (applied(locked, state, selected, actor)) return locked.view();
                var context = sources.context(state);
                Plan plan = facts.plan(context, snapshot);
                if (!plan.localVersion().equals(locked.local()) || !plan.changes().equals(locked.view().changes())) {
                    throw conflict();
                }
                facts.apply(context, snapshot, plan, selected, actor);
                var now = Timestamp.from(clock.instant());
                store.update(scope, "last_applied=:now").param("now", now).update();
                store.updateRun(scope, id, "status='APPLIED',selected=CAST(:selected AS jsonb),applied_at=:now")
                        .param("selected", store.encode(selection.selected())).param("now", now).update();
                sources.record(scope, actor, "APPLIED", id, selected.size());
                return store.run(scope, id, clock.instant()).view();
            });
        } catch (DomainForbiddenException denied) {
            throw denied;
        } catch (ReadFailure | LdapDirectoryException unavailable) {
            fail(ticket, "READY", unavailable instanceof ReadFailure r ? r.code() : "CONNECTION");
            throw conflict();
        } catch (RuntimeException failure) {
            fail(ticket, "READY", failure instanceof DomainConflictException ? "STALE" : "WRITE_FAILED");
            throw failure;
        }
    }
}
