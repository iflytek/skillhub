package com.iflytek.skillhub.service.directory;

import com.iflytek.skillhub.domain.organization.DirectoryGroup;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.Action;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.FeishuDirectoryChange;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.Resource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Under the connection lock, bulk load the exact source coordinates and lock affected JPA profiles at approval. */
@Component
class DirectoryReconciliationFacts {
    private final DirectoryGroupRepository groups;
    private final OrganizationMembershipRepository memberships;
    private final EntityManager entities;

    DirectoryReconciliationFacts(DirectoryGroupRepository groups, OrganizationMembershipRepository memberships,
                                 EntityManager entities) {
        this.groups = groups;
        this.memberships = memberships;
        this.entities = entities;
    }

    State load(Scope scope, DirectorySnapshot snapshot, boolean approving) {
        Map<String, DirectoryGroup> stored = new TreeMap<>();
        for (String id : snapshot.groups().keySet()) {
            groups.findByExternalId(scope, id).ifPresent(group -> stored.put(id, group));
        }
        var ids = stored.values().stream().map(DirectoryGroup::id).toList();
        Map<String, List<String>> edges = ids.isEmpty() ? Map.of() : groups.members(scope, ids);
        Set<String> existing = new TreeSet<>();
        edges.values().forEach(existing::addAll);
        Map<String, OrganizationMembership> known = new LinkedHashMap<>();
        Map<String, String> references = new LinkedHashMap<>();
        List<String> sources = snapshot.people().keySet().stream().map(id -> sourceId(scope, id)).toList();
        if (!sources.isEmpty() || !existing.isEmpty()) {
            var query = entities.createQuery("""
                    SELECT m FROM OrganizationMembership m
                    WHERE m.organizationId = :organization AND m.sourceType = :type
                      AND (m.sourceId IN :sources OR m.id IN :existing) ORDER BY m.id
                    """, OrganizationMembership.class)
                    .setParameter("organization", scope.organizationId()).setParameter("type", MembershipSourceType.DIRECTORY)
                    .setParameter("sources", sources).setParameter("existing", existing);
            if (approving) {
                query.setLockMode(LockModeType.PESSIMISTIC_WRITE);
            }
            for (OrganizationMembership member : query.getResultList()) {
                String prefix = scope.connectionId() + ":";
                if (member.getSourceId() == null || !member.getSourceId().startsWith(prefix)) {
                    throw new DirectoryReadFailure("LOCAL_CONFLICT");
                }
                String external = member.getSourceId().substring(prefix.length());
                if (known.put(external, member) != null || (snapshot.people().containsKey(external)
                        && (member.getStatus() == OrganizationMembershipStatus.DEPROVISIONED
                        || member.getStatus() == OrganizationMembershipStatus.SUSPENDED))) {
                    throw new DirectoryReadFailure("LOCAL_CONFLICT");
                }
                references.put(member.getId(), external);
            }
        }
        if (!references.keySet().containsAll(existing) || stored.values().stream().anyMatch(DirectoryGroup::deleted)) {
            throw new DirectoryReadFailure("LOCAL_CONFLICT");
        }
        return new State(stored, edges, known, references, existing.size());
    }

    List<FeishuDirectoryChange> changes(State state, DirectorySnapshot snapshot) {
        List<FeishuDirectoryChange> result = new ArrayList<>();
        new TreeMap<>(snapshot.people()).forEach((id, name) -> {
            var local = state.known().get(id);
            if (local == null || !Objects.equals(local.getDisplayName(), name)) {
                result.add(new FeishuDirectoryChange(local == null ? Action.ADD : Action.UPDATE,
                        Resource.USER, label(name, id)));
            }
        });
        new TreeMap<>(snapshot.groups()).forEach((id, desired) -> {
            var group = state.groups().get(id);
            String groupLabel = label(desired.name(), id);
            if (group == null || !Objects.equals(group.displayName(), desired.name())) {
                result.add(new FeishuDirectoryChange(group == null ? Action.ADD : Action.UPDATE,
                        Resource.GROUP, groupLabel));
            }
            Set<String> missing = new TreeSet<>(desired.members());
            for (String memberId : state.members(id)) {
                String external = state.references().get(memberId);
                if (!missing.remove(external)) {
                    String person = label(state.known().get(external).getDisplayName(), external);
                    result.add(new FeishuDirectoryChange(Action.REMOVE, Resource.MEMBERSHIP, groupLabel + " / " + person));
                }
            }
            for (String external : missing) {
                result.add(new FeishuDirectoryChange(Action.ADD, Resource.MEMBERSHIP,
                        groupLabel + " / " + label(snapshot.people().get(external), external)));
            }
        });
        return List.copyOf(result);
    }

    void apply(Scope scope, State state, DirectorySnapshot snapshot, Instant now) {
        snapshot.people().forEach((id, name) -> {
            OrganizationMembership local = state.known().get(id);
            if (local == null) {
                state.known().put(id, memberships.save(OrganizationMembership.directoryProvisioned(
                        scope.organizationId(), sourceId(scope, id), id, name, null, null, null, now)));
            } else if (!Objects.equals(local.getDisplayName(), name)) {
                local.updateDirectoryProfile(local.getSourceUserName(), name, local.getPrimaryEmail(),
                        local.getDepartment(), local.getEmployeeNumber(), now);
            }
        });
        entities.flush(); // JDBC edges reference the JPA profiles.
        snapshot.groups().forEach((id, desired) -> {
            DirectoryGroup group = state.groups().get(id);
            if (group == null) {
                group = groups.insert(scope, UUID.randomUUID().toString(), id, desired.name());
            }
            Set<String> removed = new LinkedHashSet<>(state.members(id));
            Set<String> added = new LinkedHashSet<>();
            for (String external : desired.members()) {
                String member = state.known().get(external).getId();
                if (!removed.remove(member)) {
                    added.add(member);
                }
            }
            groups.changeMembers(scope, group.id(), added, removed);
            if (state.groups().containsKey(id) && (!added.isEmpty() || !removed.isEmpty()
                    || !Objects.equals(group.displayName(), desired.name()))) {
                groups.update(scope, group.id(), desired.name(), false);
            }
        });
    }

    private String label(String name, String reference) {
        return name == null ? reference : name + " (" + reference + ")";
    }

    private String sourceId(Scope scope, String id) {
        return scope.connectionId() + ":" + id;
    }

    record State(Map<String, DirectoryGroup> groups, Map<String, List<String>> edges,
                 Map<String, OrganizationMembership> known, Map<String, String> references, int originalMembers) {
        List<String> members(String group) {
            return groups.containsKey(group) ? edges.getOrDefault(groups.get(group).id(), List.of()) : List.of();
        }

        boolean clearsGroup(DirectorySnapshot snapshot) {
            return snapshot.groups().entrySet().stream().anyMatch(entry -> !members(entry.getKey()).isEmpty()
                    && entry.getValue().members().isEmpty());
        }

        String version() {
            List<String> coordinates = new ArrayList<>();
            groups.forEach((key, group) -> coordinates.add(group.id() + ":" + group.revision() + ":"
                    + new TreeSet<>(members(key))));
            known.values().forEach(member -> coordinates.add(member.getId() + ":" + member.getVersion()));
            return DirectorySnapshot.fingerprint(coordinates.toArray(String[]::new));
        }
    }
}
