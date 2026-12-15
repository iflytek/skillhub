package com.iflytek.skillhub.service.directory;

import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Group;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Person;
import com.iflytek.skillhub.auth.connection.ldap.LdapSyncReader.Snapshot;
import com.iflytek.skillhub.dto.LdapSyncDtos.Change;
import com.iflytek.skillhub.dto.LdapSyncDtos.Context;
import com.iflytek.skillhub.dto.LdapSyncDtos.Plan;
import com.iflytek.skillhub.service.directory.LdapPersonStore.Binding;
import com.iflytek.skillhub.service.directory.LdapPersonStore.GroupRow;
import com.iflytek.skillhub.service.directory.LdapPersonStore.Member;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Plans retain only display data and opaque IDs. Rebuild the write coordinates from trusted facts on confirmation. */
final class LdapSyncDiff {
    record Item(Change change, String subject, String group) {}
    private final Context context;
    private final LdapSyncProfiles profiles;
    private final Map<String, List<Binding>> bindings;
    private final Map<String, List<Member>> byUser = new HashMap<>();
    private final Map<String, Member> byId = new HashMap<>();
    private final Map<String, Member> locals = new LinkedHashMap<>();
    private final Set<String> sourceIds = new HashSet<>();
    private final Set<String> emails = new HashSet<>();
    private final Set<String> logins = new HashSet<>();
    private final Set<String> duplicate = new HashSet<>();
    private final Set<String> eligible = new HashSet<>();
    private final Map<String, String> prerequisites = new HashMap<>();
    private final Map<String, Person> people = new HashMap<>();
    private final Map<String, Member> targets = new HashMap<>();
    private final Map<String, GroupRow> localGroups = new LinkedHashMap<>();
    private final Map<String, Group> groups = new HashMap<>();
    private final Map<String, List<String>> edges;
    private final List<Item> items = new ArrayList<>();
    private final Plan plan;

    LdapSyncDiff(Context context, Snapshot snapshot, List<Member> members, List<Binding> identities,
                 List<String> mismatchedSubjects, List<GroupRow> groupRows, Map<String, List<String>> edges,
                 LdapSyncProfiles profiles) {
        this.context = context;
        this.edges = edges;
        this.profiles = profiles;
        this.bindings = identities.stream().collect(Collectors.groupingBy(Binding::subject));
        // Preserve a cross-domain conflict only when no binding exists in this source's identity domain.
        for (String subject : mismatchedSubjects) bindings.putIfAbsent(subject, List.of());
        for (Person person : snapshot.people()) people.put(person.id(), person);
        for (Member member : members) {
            byId.put(member.id(), member);
            if (member.subject() != null) locals.put(member.subject(), member);
            if (member.user() != null && !member.status().equals("DEPROVISIONED")) {
                byUser.computeIfAbsent(member.user(), ignored -> new ArrayList<>()).add(member);
            }
            if ("DIRECTORY".equals(member.source())) sourceIds.add(member.sourceId());
            // A recreated entry may reuse a former login, but never an existing membership or registration.
            if (member.ownedBy(context) && !people.containsKey(member.subject())) continue;
            index(emails, member.email(), member.contact(), member.accountEmail());
            index(logins, member.login(), member.accountLogin());
        }
        Set<String> existingLogins = new HashSet<>();
        Set<String> existingEmails = new HashSet<>();
        Set<String> existingTargets = new HashSet<>();
        for (Person person : snapshot.people()) {
            detectDuplicate(existingLogins, person.login());
            detectDuplicate(existingEmails, person.email());
            Binding binding = referenceBinding(person.id());
            if (binding != null && !existingTargets.add(binding.user())) duplicate.add("user:" + binding.user());
        }
        for (Person person : snapshot.people()) person(person);
        for (Member member : locals.values()) {
            if (!people.containsKey(member.subject())) unavailable(member, true);
        }
        for (GroupRow row : groupRows) localGroups.put(row.external(), row);
        for (Group group : snapshot.groups()) group(group);
        for (GroupRow row : groupRows) {
            if (!row.deleted() && !groups.containsKey(row.external())) {
                add("REMOVE_GROUP", null, row.external(), row.name(), "MAPPING_REVIEW", List.of());
            }
        }
        String version = profiles.digest(List.of(context, members, identities, groupRows, new java.util.TreeMap<>(edges)));
        plan = new Plan(version, items.stream().map(Item::change).toList());
    }

    private static void index(Set<String> target, String... values) {
        for (String value : values) if (value != null) target.add(key(value));
    }

    private static String key(String value) { return value == null ? null : value.strip().toLowerCase(Locale.ROOT); }

    private void detectDuplicate(Set<String> seen, String value) {
        if (value != null && !seen.add(key(value))) duplicate.add(key(value));
    }

    private Binding activeBinding(String subject) {
        List<Binding> matches = bindings.get(subject);
        return matches != null && matches.size() == 1 && matches.getFirst().active() ? matches.getFirst() : null;
    }

    Binding referenceBinding(String subject) {
        Binding binding = activeBinding(subject);
        return binding != null && binding.paired() ? binding : null;
    }

    private void person(Person person) {
        String subject = person.id();
        Member member = locals.get(subject);
        if (member != null) {
            if (member.managed() && !member.ownedBy(context)) {
                conflict(subject, label(person), "IDENTITY_CONFLICT");
            } else if (person.disabled()) {
                unavailable(member, false);
            } else if (member.status().equals("DEPROVISIONED")) {
                conflict(subject, member.label(), "DEPROVISIONED");
            } else if (!member.managed()) {
                Binding binding = referenceBinding(subject);
                if (binding == null || !member.binding().equals(binding.id()) || !binding.user().equals(member.user())
                        || !member.status().equals("ACTIVE")) {
                    conflict(subject, label(person), "IDENTITY_CONFLICT");
                } else eligible.add(subject);
            } else {
                managed(person, member);
            }
            return;
        }
        if (person.disabled()) {
            conflict(subject, label(person), "DISABLED");
        } else if (invalid(person)) {
            conflict(subject, label(person), "INVALID_PROFILE");
        } else if (sourceIds.contains(context.connectionId() + ":" + subject)) {
            conflict(subject, label(person), "IDENTITY_CONFLICT");
        } else if (bindings.containsKey(subject)) {
            Binding binding = referenceBinding(subject);
            List<Member> matches = binding == null ? List.of() : byUser.getOrDefault(binding.user(), List.of());
            if (matches.size() != 1 || !"ACTIVE".equals(matches.getFirst().status()) || matches.getFirst().subject() != null
                    || duplicate.contains("user:" + binding.user())) {
                conflict(subject, label(person), "IDENTITY_CONFLICT");
                return;
            }
            Member target = matches.getFirst();
            targets.put(subject, target);
            require(person, "REFERENCE", target.source());
        } else if (emails.contains(key(person.email())) || logins.contains(key(person.login()))
                || duplicate.contains(key(person.login())) || duplicate.contains(key(person.email()))) {
            conflict(subject, label(person), "WEAK_MATCH");
        } else {
            require(person, "ADD_USER", profile(person));
        }
    }

    private void managed(Person person, Member member) {
        String subject = person.id();
        Binding binding = activeBinding(subject);
        if (member.status().equals("SUSPENDED") && !member.suspended()) {
            conflict(subject, member.label(), "MANUAL_SUSPENSION");
        } else if (invalid(person)) {
            conflict(subject, label(person), "INVALID_PROFILE");
        } else if (bindings.containsKey(subject) && (binding == null || !binding.user().equals(member.user()))) {
            conflict(subject, label(person), "IDENTITY_CONFLICT");
        } else {
            if (member.suspended()) require(person, "RESTORE", "RESTORE");
            eligible.add(subject);
            if (!Objects.equals(member.display(), normalized(person.displayName()))
                    || !Objects.equals(member.login(), normalized(person.login()))
                    || !Objects.equals(member.department(), normalized(person.department()))
                    || !Objects.equals(member.number(), normalized(person.employeeNumber()))
                    || !Objects.equals(member.contact(), person.email())) {
                add("UPDATE_USER", subject, null, label(person), profile(person), List.of());
            }
        }
    }

    private boolean invalid(Person p) {
        return context.connectionId().length() + 1 + p.id().length() > 256 || !p.id().equals(p.id().strip())
                || p.login().length() > 256 || tooLong(p.displayName(), 128) || tooLong(p.email(), 256)
                || tooLong(p.department(), 256) || tooLong(p.employeeNumber(), 128);
    }

    private static boolean tooLong(String value, int limit) { return value != null && value.length() > limit; }
    private static String normalized(String value) { return value == null ? null : value.trim(); }
    private static String label(Person p) { return p.displayName() == null ? p.login() : p.displayName(); }
    private static String profile(Person p) {
        return Stream.of(p.login(), p.department(), p.employeeNumber(), p.email()).filter(Objects::nonNull)
                .collect(Collectors.joining(" · "));
    }

    private void unavailable(Member member, boolean missing) {
        String subject = member.subject();
        if (!member.managed()) {
            add("UNLINK", subject, null, member.label(), missing ? "MISSING_REFERENCE" : "DISABLED_REFERENCE", List.of());
        } else if (!member.ownedBy(context)) {
            conflict(subject, member.label(), "IDENTITY_CONFLICT");
        } else if (member.status().equals("DEPROVISIONED")) {
            conflict(subject, member.label(), "DEPROVISIONED");
        } else if (member.status().equals("SUSPENDED")) {
            if (!member.suspended()) conflict(subject, member.label(), "MANUAL_SUSPENSION");
        } else if (member.owner()) {
            conflict(subject, member.label(), "OWNER_PROTECTED");
        } else {
            add(missing ? "MISSING" : "SUSPEND", subject, null, member.label(), missing ? "MISSING" : "DISABLED", List.of());
        }
    }

    private void require(Person person, String action, String detail) {
        String id = add(action, person.id(), null, label(person), detail, List.of());
        prerequisites.put(person.id(), id);
        eligible.add(person.id());
    }

    private void group(Group group) {
        groups.put(group.id(), group);
        GroupRow local = localGroups.get(group.id());
        String dependency = null;
        if (group.id().length() > 256 || group.name().length() > 256) {
            add("CONFLICT", null, group.id(), group.name(), "INVALID_PROFILE", List.of());
            return;
        }
        if (local == null || local.deleted()) {
            dependency = add("ADD_GROUP", null, group.id(), group.name(), "MAPPING_REVIEW", List.of());
        } else if (!local.name().equals(group.name())) {
            add("UPDATE_GROUP", null, group.id(), group.name(), local.name(), List.of());
        }
        Set<String> remaining = new java.util.LinkedHashSet<>();
        if (local != null) remaining.addAll(edges.getOrDefault(local.id(), List.of()));
        for (String subject : group.members()) {
            Member member = locals.get(subject);
            if ((member != null && remaining.remove(member.id())) || !eligible.contains(subject)) continue;
            List<String> requires = Stream.of(prerequisites.get(subject), dependency).filter(Objects::nonNull).toList();
            add("JOIN", subject, group.id(), label(people.get(subject)), group.name(), requires);
        }
        for (String id : remaining) {
            Member member = byId.get(id);
            if (member != null && eligible.contains(member.subject())) {
                add("LEAVE", member.subject(), group.id(), member.label(), group.name(), List.of());
            }
        }
    }

    private void conflict(String subject, String label, String reason) {
        add("CONFLICT", subject, null, label, reason, List.of());
    }

    private String add(String action, String subject, String group, String label, String detail, List<String> requires) {
        String id = profiles.digest(List.of(context.connectionId(), action, Objects.toString(subject, ""), Objects.toString(group, "")));
        String groupId = group == null ? null : profiles.digest(List.of(context.connectionId(), group));
        items.add(new Item(new Change(id, action, label, detail, groupId, requires, !action.equals("CONFLICT")), subject, group));
        return id;
    }

    Plan plan() { return plan; }
    List<Item> items() { return items; }
    Person person(String subject) { return people.get(subject); }
    Group group(String id) { return groups.get(id); }
    Member local(String subject) { return locals.get(subject); }
    Member target(String subject) { return targets.get(subject); }
    GroupRow localGroup(String external) { return localGroups.get(external); }
    List<String> members(String group) { return edges.getOrDefault(group, List.of()); }
}
