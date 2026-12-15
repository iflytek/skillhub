package com.iflytek.skillhub.service.directory;

import static com.iflytek.skillhub.service.directory.LdapSyncProfiles.invalid;
import static com.iflytek.skillhub.service.directory.LdapSyncStore.conflict;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryClient;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryException;
import com.iflytek.skillhub.auth.connection.ldap.LdapDirectoryIdentity;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Person;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationException;
import com.iflytek.skillhub.auth.federation.association.EnterpriseIdentityAssociationFailure;
import com.iflytek.skillhub.auth.federation.association.PreProvisionedLoginSubject;
import com.iflytek.skillhub.config.LdapSyncProperties;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.LdapSyncDtos.Batch;
import com.iflytek.skillhub.dto.LdapSyncDtos.BatchRow;
import com.iflytek.skillhub.dto.LdapSyncDtos.Context;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import com.iflytek.skillhub.service.EnterpriseLdapConnectionService;
import com.iflytek.skillhub.service.EnterpriseLdapConnectionService.ActiveConnection;
import com.iflytek.skillhub.service.directory.LdapBatchStore.Member;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** A directory read and a second, independent login lookup precede each short registration transaction. */
@Service
public class LdapBatchRegistration {
    private final ObjectProvider<LdapSyncService> sources;
    private final EnterpriseLdapConnectionService connections;
    private final LdapDirectoryClient ldap;
    private final LdapBatchStore store;
    private final LdapSyncProfiles profiles;
    private final LdapSyncProperties limits;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final Clock clock;
    private final TransactionTemplate transactions;

    public LdapBatchRegistration(ObjectProvider<LdapSyncService> sources, EnterpriseLdapConnectionService connections,
            LdapDirectoryClient ldap, LdapBatchStore store, LdapSyncProfiles profiles, LdapSyncProperties limits,
            AuditLogService audit, RequestIdAccessor requestIds, Clock clock, PlatformTransactionManager manager) {
        this.sources = sources;
        this.connections = connections;
        this.ldap = ldap;
        this.store = store;
        this.profiles = profiles;
        this.limits = limits;
        this.audit = audit;
        this.requestIds = requestIds;
        this.clock = clock;
        this.transactions = new TransactionTemplate(manager);
    }

    private record Evidence(Member member, String loginEmail, String directoryEmail) {}
    private record Review(List<BatchRow> rows, List<Evidence> ready) {}

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Batch check(Context context, List<String> membershipIds, String actor) {
        authorize(context, actor);
        if (membershipIds == null || membershipIds.isEmpty() || membershipIds.size() > limits.maxUsers()
                || membershipIds.stream().anyMatch(id -> id == null || id.isBlank() || id.length() > 64)
                || new HashSet<>(membershipIds).size() != membershipIds.size()) throw invalid();
        var active = login(context);
        var review = review(context, membershipIds, active);
        var batch = new Batch(UUID.randomUUID().toString(), review.rows(),
                clock.instant().truncatedTo(ChronoUnit.MICROS).plus(15, ChronoUnit.MINUTES), false);
        return transactions.execute(status -> {
            lock(context, actor, active);
            store.save(context, actor, batch, fingerprint(context, active, review.ready()));
            return batch;
        });
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Batch confirm(Context context, String batchId, String actor) {
        authorize(context, actor);
        var checked = store.load(context, batchId, actor, false);
        var batch = checked.batch();
        if (batch.applied()) return batch;
        List<String> selected = batch.rows().stream().filter(row -> "READY".equals(row.status()))
                .map(BatchRow::membershipId).toList();
        if (selected.isEmpty() || !clock.instant().isBefore(batch.expiresAt())) throw conflict();
        var active = login(context);
        var review = review(context, selected, active);
        return transactions.execute(status -> {
            lock(context, actor, active);
            var current = store.load(context, batchId, actor, true);
            if (current.batch().applied()) return current.batch();
            if (!clock.instant().isBefore(batch.expiresAt()) || review.ready().size() != selected.size()
                    || !current.fingerprint().equals(fingerprint(context, active, review.ready()))) throw conflict();
            var members = store.members(context, selected, true);
            if (review.ready().stream().anyMatch(item -> !item.member().equals(members.get(item.member().id())))
                    || !conflicts(context, review.ready()).isEmpty()) throw conflict();
            var now = clock.instant();
            for (var item : review.ready()) {
                var grant = store.register(context, item.member(), batchId, now);
                var detail = JsonNodeFactory.instance.objectNode().put("batchId", batchId)
                        .put("membershipId", item.member().id()).put("registrationId", grant.id())
                        .put("generation", grant.generation()).put("sourceId", context.connectionId());
                audit.recordOrganizationLoginConnection(actor, "LDAP_REGISTRATION_CREATED", context.organizationId(),
                        context.loginConnectionId(), requestIds.current(), true, detail.toString());
            }
            store.complete(batchId, clock.instant());
            return new Batch(batchId, batch.rows(), batch.expiresAt(), true);
        });
    }

    private void authorize(Context expected, String actor) {
        var current = sources.getObject().context(expected.organizationId(), expected.connectionId(), actor);
        if (!expected.equals(current) || current.loginConnectionId() == null) throw conflict();
    }

    private ActiveConnection login(Context c) {
        var active = connections.requireActive(c.organizationId(), c.loginConnectionId());
        if (!c.authority().equals(active.configuration().authority())
                || !c.subjectType().equals(active.configuration().directoryType().subjectType().value())) throw conflict();
        return active;
    }

    private void lock(Context context, String actor, ActiveConnection active) {
        // Same organization and login lock order as single registration, withdrawal and association.
        try {
            connections.lockCurrent(active);
        } catch (DomainNotFoundException unavailable) {
            throw conflict();
        }
        store.lockSource(context.organizationId(), context.connectionId(), context.loginConnectionId());
        store.lockActor(context.organizationId(), actor);
        authorize(context, actor);
    }

    private String fingerprint(Context c, ActiveConnection active, List<Evidence> entries) {
        return profiles.digest(List.of(c, active.revisionId(), active.secretVersion(), entries));
    }

    private Review review(Context context, List<String> selection, ActiveConnection active) {
        var members = store.members(context, selection, false);
        var people = sources.getObject().readForBatch(context).people().stream()
                .collect(Collectors.toMap(Person::id, Function.identity()));
        var reasons = new HashMap<String, String>();
        var eligible = new LinkedHashMap<String, Member>();
        for (var id : selection) {
            var member = members.get(id);
            if (member == null) reasons.put(id, "INELIGIBLE");
            else if (member.blocked() != null) reasons.put(id, member.blocked());
            else {
                var person = people.get(member.subject());
                if (person == null) reasons.put(id, "NO_MATCH");
                else if (person.disabled()) reasons.put(id, "SUSPENDED");
                else if (!person.login().equals(member.login())) reasons.put(id, "IDENTITY_CONFLICT");
                else eligible.put(id, member);
            }
        }
        List<Evidence> verified = new ArrayList<>();
        if (!eligible.isEmpty()) {
            try {
                ldap.withLoginLookup(active.configuration(), connections.secret(active), lookup -> {
                    for (var member : eligible.values()) {
                        try {
                            LdapDirectoryIdentity identity = lookup.apply(member.login());
                            if (!identity.subject().equals(member.subject())) {
                                reasons.put(member.id(), "IDENTITY_CONFLICT");
                            } else {
                                verified.add(new Evidence(member, identity.email(), people.get(member.subject()).email()));
                            }
                        } catch (LdapDirectoryException failure) {
                            reasons.put(member.id(), switch (failure.reason()) {
                                case AMBIGUOUS_IDENTITY -> "AMBIGUOUS";
                                case INVALID_CREDENTIALS -> "NO_MATCH";
                                case INVALID_CONFIGURATION, UNAVAILABLE -> "UNAVAILABLE";
                            });
                        }
                    }
                    return null;
                });
            } catch (LdapDirectoryException | DomainNotFoundException unavailable) {
                throw conflict();
            }
        }
        var blocked = conflicts(context, verified);
        for (var id : blocked) reasons.put(id, "IDENTITY_CONFLICT");
        var rows = selection.stream().map(id -> new BatchRow(id, members.containsKey(id) ? members.get(id).label() : "",
                reasons.getOrDefault(id, "READY"))).toList();
        return new Review(rows, verified.stream().filter(item -> !blocked.contains(item.member().id())).toList());
    }

    private Set<String> conflicts(Context context, List<Evidence> entries) {
        var owners = new HashMap<String, String>();
        var blocked = new HashSet<String>();
        for (var item : entries) {
            var member = item.member();
            Stream.of(item.loginEmail(), item.directoryEmail(), member.contact(), member.primaryEmail())
                    .filter(Objects::nonNull).filter(value -> !value.isBlank()).forEach(email -> {
                        String other = owners.putIfAbsent(email.strip().toLowerCase(Locale.ROOT), member.id());
                        if (other != null && !other.equals(member.id())) {
                            blocked.add(other);
                            blocked.add(member.id());
                        }
                    });
        }
        for (var email : store.conflictingEmails(context.organizationId(), owners.keySet())) blocked.add(owners.get(email));
        return blocked;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void invalidate(String organizationId, String membershipId) {
        store.invalidate(organizationId, membershipId, clock.instant());
    }

    /** A paused directory can still prove existing ownership. No directory bind is needed to redeem a grant. */
    public void requireAdmission(ActiveConnection active, PreProvisionedLoginSubject claim, String email, boolean lock) {
        var context = new Context(active.organizationId(), claim.getBatchSourceId(), active.connectionId(),
                active.configuration().authority(), active.configuration().directoryType().subjectType().value(), 0);
        if (lock) store.lockSource(context.organizationId(), context.connectionId(), context.loginConnectionId());
        if (!sources.getObject().paired(context.organizationId(), context.connectionId(), context.loginConnectionId())) {
            throw conflict();
        }
        var member = store.admission(context, claim.getId(), claim.getAdmissionGeneration(), claim.getSubjectValue(), lock);
        if (!conflicts(context, List.of(new Evidence(member, email, null))).isEmpty()) {
            throw new EnterpriseIdentityAssociationException(EnterpriseIdentityAssociationFailure.EXPLICIT_LINK_REQUIRED);
        }
    }
}
