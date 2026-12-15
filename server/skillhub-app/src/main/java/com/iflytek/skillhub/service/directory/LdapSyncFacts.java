package com.iflytek.skillhub.service.directory;

import static com.iflytek.skillhub.service.directory.LdapSyncStore.conflict;

import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Person;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Snapshot;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.dto.LdapSyncDtos.Candidate;
import com.iflytek.skillhub.dto.LdapSyncDtos.Context;
import com.iflytek.skillhub.dto.LdapSyncDtos.Employee;
import com.iflytek.skillhub.dto.LdapSyncDtos.Plan;
import com.iflytek.skillhub.service.directory.LdapPersonStore.GroupRow;
import com.iflytek.skillhub.service.directory.LdapPersonStore.Link;
import com.iflytek.skillhub.service.directory.LdapSyncDiff.Item;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The caller authorizes, locks the organization/source and audits the selected set in the same transaction. */
@Service
public class LdapSyncFacts {
    private final LdapPersonStore store;
    private final LdapSyncProfiles profiles;
    private final DirectoryGroupRepository groups;
    private final OrganizationMembershipRepository memberships;
    private final EntityManager entities;
    private final LdapBatchRegistration registration;
    private final Clock clock;

    LdapSyncFacts(LdapPersonStore store, LdapSyncProfiles profiles, DirectoryGroupRepository groups,
                  OrganizationMembershipRepository memberships, EntityManager entities,
                  LdapBatchRegistration registration, Clock clock) {
        this.store = store;
        this.profiles = profiles;
        this.groups = groups;
        this.memberships = memberships;
        this.entities = entities;
        this.registration = registration;
        this.clock = clock;
    }

    public List<Candidate> candidates(Context context) { return store.candidates(context); }
    public List<Employee> employees(Context context) { return store.employees(context); }

    @Transactional(propagation = Propagation.MANDATORY)
    public void unlink(Context context, String membershipId, String referenceVersion, String actor) {
        store.unlink(context, membershipId, referenceVersion);
    }

    public Plan plan(Context context, Snapshot snapshot) {
        return diff(context, snapshot).plan();
    }

    private LdapSyncDiff diff(Context context, Snapshot snapshot) {
        var rows = store.groups(context);
        var edges = groups.members(context.scope(), rows.stream().map(GroupRow::id).toList());
        return new LdapSyncDiff(context, snapshot, store.members(context), store.bindings(context),
                store.mismatchedSubjects(context), rows, edges, profiles);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public int autoSuspend(Context context, Snapshot snapshot, Plan initial, String actor) {
        store.lockMembers(context);
        var diff = diff(context, snapshot);
        if (!diff.plan().localVersion().equals(initial.localVersion())) return 0;
        Set<String> candidates = initial.changes().stream().filter(change -> "SUSPEND".equals(change.action()))
                .map(change -> change.id()).collect(Collectors.toSet());
        var disabled = diff.items().stream().filter(item -> "SUSPEND".equals(item.change().action())
                && candidates.contains(item.change().id())).toList();
        if (!disabled.isEmpty()) write(context, diff, disabled);
        return disabled.size();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void apply(Context context, Snapshot snapshot, Plan plan, Set<String> selected, String actor) {
        store.lockMembers(context);
        var diff = diff(context, snapshot);
        if (selected.isEmpty() || !diff.plan().equals(plan)) throw conflict();
        var changes = diff.items().stream().filter(item -> selected.contains(item.change().id())).toList();
        if (changes.size() != selected.size() || changes.stream().anyMatch(item -> !item.change().selectable()
                || !selected.containsAll(item.change().requires()))) throw conflict();
        write(context, diff, changes);
    }

    private void write(Context context, LdapSyncDiff diff, List<Item> changes) {
        List<String> ids = changes.stream().filter(item -> switch (item.change().action()) {
            case "UPDATE_USER", "SUSPEND", "MISSING", "RESTORE" -> true;
            default -> false;
        }).map(item -> diff.local(item.subject()).id()).distinct().toList();
        Map<String, OrganizationMembership> existing = memberships.findByOrganizationIdAndIdIn(context.organizationId(), ids)
                .stream().collect(Collectors.toMap(OrganizationMembership::getId, Function.identity()));
        var now = clock.instant();
        Map<String, Link> links = new HashMap<>();
        Map<String, List<Item>> byGroup = new LinkedHashMap<>();
        for (Item item : changes) {
            if (item.group() != null) {
                byGroup.computeIfAbsent(item.group(), ignored -> new ArrayList<>()).add(item);
                continue;
            }
            String subject = item.subject();
            Person person = diff.person(subject);
            var local = diff.local(subject);
            switch (item.change().action()) {
                case "ADD_USER" -> {
                    var member = OrganizationMembership.directoryProvisioned(context.organizationId(),
                            context.connectionId() + ":" + subject, person.login(), person.displayName(), null,
                            person.department(), person.employeeNumber(), now);
                    entities.persist(member);
                    links.put(subject, new Link(person, member.getId(), null));
                }
                case "REFERENCE" -> links.put(subject, new Link(person, diff.target(subject).id(), diff.referenceBinding(subject)));
                case "UNLINK" -> store.unlink(context, local.id(), local.reference());
                case "UPDATE_USER" -> {
                    var member = existing.get(local.id());
                    member.updateDirectoryProfile(person.login(), person.displayName(), member.getPrimaryEmail(),
                            person.department(), person.employeeNumber(), now);
                    store.profile(context, person);
                }
                case "SUSPEND", "MISSING" -> {
                    // The registration service must mark re-enrollable claims before the member trigger closes the rest.
                    registration.invalidate(context.organizationId(), local.id());
                    store.markSuspended(context, local.id());
                    existing.get(local.id()).applyDirectoryActive(false, now);
                }
                case "RESTORE" -> existing.get(local.id()).applyDirectoryActive(true, now);
                default -> throw conflict();
            }
        }
        // JDBC links and edges must see the new membership rows, including the effects of lifecycle triggers.
        entities.flush();
        for (Link link : links.values()) store.insert(context, link);
        byGroup.forEach((external, items) -> writeGroup(context, diff, external, items, links));
    }

    private void writeGroup(Context context, LdapSyncDiff diff, String external, List<Item> items, Map<String, Link> links) {
        var group = diff.localGroup(external);
        boolean remove = false;
        String name = group == null ? null : group.name();
        Set<String> added = new HashSet<>();
        Set<String> removed = new HashSet<>();
        for (var item : items) {
            switch (item.change().action()) {
                case "ADD_GROUP", "UPDATE_GROUP" -> name = diff.group(external).name();
                case "REMOVE_GROUP" -> {
                    remove = true;
                    removed.addAll(diff.members(group.id()));
                }
                case "JOIN" -> {
                    var link = links.get(item.subject());
                    added.add(link == null ? diff.local(item.subject()).id() : link.membership());
                }
                case "LEAVE" -> removed.add(diff.local(item.subject()).id());
                default -> throw conflict();
            }
        }
        String id = group == null ? groups.insert(context.scope(), UUID.randomUUID().toString(), external, name).id()
                : groups.update(context.scope(), group.id(), name, remove).id();
        groups.changeMembers(context.scope(), id, added, removed);
    }
}
