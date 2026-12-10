package com.iflytek.skillhub.service.directory;

import com.iflytek.skillhub.domain.organization.DirectoryGroup;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.organization.MembershipSourceType;
import com.iflytek.skillhub.domain.organization.OrganizationMembership;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipRepository;
import com.iflytek.skillhub.domain.organization.OrganizationMembershipStatus;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.Action;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.FeishuDirectoryChange;
import com.iflytek.skillhub.dto.FeishuDirectoryResponses.Resource;
import com.iflytek.skillhub.service.directory.FeishuDirectoryClient.Snapshot;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Calculates and applies differences while the caller holds the connection lock. */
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

    State load(Scope scope, String groupId, Snapshot snapshot) {
        DirectoryGroup group = groups.findByExternalId(scope, groupId).orElse(null);
        Set<String> existing = group == null ? Set.of()
                : new LinkedHashSet<>(groups.members(scope, List.of(group.id())).getOrDefault(group.id(), List.of()));
        Map<String, OrganizationMembership> byExternalId = new LinkedHashMap<>();
        for (var member : snapshot.members()) {
            memberships.findByOrganizationIdAndSource(scope.organizationId(), MembershipSourceType.DIRECTORY,
                    sourceId(scope, member.id())).ifPresent(membership -> byExternalId.put(member.id(), membership));
        }
        return new State(group, existing, byExternalId);
    }

    List<FeishuDirectoryChange> changes(Scope scope, State state, Snapshot snapshot) {
        List<FeishuDirectoryChange> result = new ArrayList<>();
        if (state.group() == null || !state.group().displayName().equals(snapshot.groupName())) {
            result.add(new FeishuDirectoryChange(state.group() == null ? Action.ADD : Action.UPDATE,
                    Resource.GROUP, snapshot.groupName()));
        }
        Set<String> retained = new LinkedHashSet<>();
        for (var member : snapshot.members()) {
            var local = state.known().get(member.id());
            if (local == null || !Objects.equals(local.getDisplayName(), member.displayName())) {
                result.add(new FeishuDirectoryChange(local == null ? Action.ADD : Action.UPDATE,
                        Resource.USER, label(member.displayName(), member.id())));
            }
            if (local == null || !state.edges().contains(local.getId())) {
                result.add(new FeishuDirectoryChange(Action.ADD, Resource.MEMBERSHIP, label(member.displayName(), member.id())));
            }
            if (local != null) {
                retained.add(local.getId());
            }
        }
        for (String id : state.edges()) {
            if (!retained.contains(id)) {
                String label = memberships.findByOrganizationIdAndId(scope.organizationId(), id)
                        .map(member -> label(member.getDisplayName(), member.getSourceUserName())).orElse(id);
                result.add(new FeishuDirectoryChange(Action.REMOVE, Resource.MEMBERSHIP, label));
            }
        }
        return List.copyOf(result);
    }

    void apply(Scope scope, String externalGroupId, State state, Snapshot snapshot, Instant now) {
        DirectoryGroup group = state.group();
        if (group == null) {
            group = groups.insert(scope, UUID.randomUUID().toString(), externalGroupId, snapshot.groupName());
        }
        Set<String> desired = new LinkedHashSet<>();
        for (var member : snapshot.members()) {
            OrganizationMembership local = state.known().get(member.id());
            if (local == null) {
                local = memberships.save(OrganizationMembership.directoryProvisioned(
                        scope.organizationId(), sourceId(scope, member.id()), member.id(),
                        member.displayName(), null, null, null, now));
            } else if (!Objects.equals(local.getDisplayName(), member.displayName())) {
                local.updateDirectoryProfile(local.getSourceUserName(), member.displayName(), local.getPrimaryEmail(),
                        local.getDepartment(), local.getEmployeeNumber(), now);
                memberships.save(local);
            }
            desired.add(local.getId());
        }
        Set<String> added = new LinkedHashSet<>(desired);
        added.removeAll(state.edges());
        Set<String> removed = new LinkedHashSet<>(state.edges());
        removed.removeAll(desired);
        // JDBC inserts the edges directly, so its FK must see the newly persisted JPA users.
        entities.flush();
        groups.changeMembers(scope, group.id(), added, removed);
        if (state.group() != null && (!added.isEmpty() || !removed.isEmpty()
                || !group.displayName().equals(snapshot.groupName()))) {
            groups.update(scope, group.id(), snapshot.groupName(), false);
        }
    }

    private String label(String name, String reference) {
        return name == null ? reference : name + " (" + reference + ")";
    }

    private String sourceId(Scope scope, String id) {
        return scope.connectionId() + ":" + id;
    }

    record State(DirectoryGroup group, Set<String> edges, Map<String, OrganizationMembership> known) {
        State {
            if ((group != null && group.deleted()) || known.values().stream()
                    .anyMatch(m -> m.getStatus() == OrganizationMembershipStatus.DEPROVISIONED
                            || m.getStatus() == OrganizationMembershipStatus.SUSPENDED)) {
                throw new DomainConflictException("error.directory.reconciliation.inactive-member");
            }
        }

        String version() {
            List<String> coordinates = new ArrayList<>();
            if (group != null) {
                coordinates.add(group.id() + ":" + group.revision());
            }
            coordinates.addAll(edges.stream().sorted().toList());
            coordinates.addAll(known.values().stream()
                    .map(m -> m.getId() + ":" + m.getVersion()).sorted().toList());
            return String.join(",", coordinates);
        }
    }
}
