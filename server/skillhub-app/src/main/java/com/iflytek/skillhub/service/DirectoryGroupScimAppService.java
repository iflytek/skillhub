package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.service.ScimGroupPayload.badRequest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.config.DirectoryProvisioningProperties;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.DirectoryGroup;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository;
import com.iflytek.skillhub.domain.organization.DirectoryGroupRepository.Scope;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.ScimGroupResource;
import com.iflytek.skillhub.dto.ScimUserResource.ScimMeta;
import com.iflytek.skillhub.exception.ScimProtocolException;
import com.iflytek.skillhub.service.ScimGroupPayload.GroupData;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DirectoryGroupScimAppService {

    private final DirectoryConnectionAppService connections;
    private final DirectoryGroupRepository groups;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final DirectoryProvisioningProperties properties;
    private final ObjectMapper mapper;
    private final ScimGroupPayload payload;

    public DirectoryGroupScimAppService(
            DirectoryConnectionAppService connections,
            DirectoryGroupRepository groups,
            AuditLogService audit,
            RequestIdAccessor requestIds,
            DirectoryProvisioningProperties properties,
            ObjectMapper mapper
    ) {
        this.connections = connections;
        this.groups = groups;
        this.audit = audit;
        this.requestIds = requestIds;
        this.properties = properties;
        this.mapper = mapper;
        this.payload = new ScimGroupPayload(properties, mapper);
    }

    public boolean available(Scope scope) {
        return properties.isGroupsEnabled() && properties.allows(scope.organizationId())
                && connectionAvailable(scope, false);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ScimGroupResource.Page list(Scope scope, int startIndex, int count, String filter, boolean excludeMembers) {
        requireAvailable(scope, false);
        if (startIndex < 1 || startIndex > properties.getMaxStartIndex()
                || count < 0 || count > properties.getMaxPageCount()) {
            throw badRequest("invalidValue", "Invalid SCIM pagination");
        }
        var parsed = payload.filter(filter);
        var page = groups.list(scope, new DirectoryGroupRepository.Filter(parsed.externalId(), parsed.displayName()),
                startIndex - 1, count);
        var memberIds = excludeMembers ? Map.<String, List<String>>of()
                : groups.members(scope, page.groups().stream().map(DirectoryGroup::id).toList());
        List<ScimGroupResource> resources = page.groups().stream()
                .map(group -> resource(scope, group, excludeMembers ? null : memberIds.getOrDefault(group.id(), List.of())))
                .toList();
        return new ScimGroupResource.Page(
                List.of("urn:ietf:params:scim:api:messages:2.0:ListResponse"),
                page.total(), startIndex, resources.size(), resources);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ScimGroupResource get(Scope scope, String id, boolean excludeMembers) {
        requireAvailable(scope, false);
        DirectoryGroup group = requireGroup(scope, id);
        return resource(scope, group, excludeMembers ? null : members(scope, id));
    }

    @Transactional
    public Creation create(Scope scope, JsonNode request) {
        requireAvailable(scope, true);
        GroupData data = payload.read(request);
        if (data.externalId() != null) {
            var existing = groups.findByExternalId(scope, data.externalId());
            if (existing.isPresent()) {
                DirectoryGroup group = existing.get();
                if (group.deleted()) {
                    throw new ScimProtocolException(HttpStatus.CONFLICT, "uniqueness",
                            "SCIM group externalId belongs to a deleted resource");
                }
                return new Creation(resource(scope, group, members(scope, group.id())), false);
            }
        }
        validateMembers(scope, data.members());
        DirectoryGroup group = groups.insert(scope, UUID.randomUUID().toString(), data.externalId(), data.displayName());
        groups.changeMembers(scope, group.id(), data.members(), Set.of());
        record(scope, group.id(), "DIRECTORY_GROUP_CREATED");
        return new Creation(resource(scope, group, sorted(data.members())), true);
    }

    @Transactional
    public ScimGroupResource replace(Scope scope, String id, JsonNode request, String ifMatch) {
        requireAvailable(scope, true);
        DirectoryGroup group = requireGroup(scope, id);
        DirectoryScimAppService.requireVersion(Long.toString(group.revision()), ifMatch);
        GroupData data = payload.read(request);
        if (data.externalId() != null && !Objects.equals(group.externalId(), data.externalId())) {
            throw badRequest("mutability", "SCIM group externalId cannot be changed");
        }
        validateMembers(scope, data.members());
        return update(scope, group, Set.copyOf(members(scope, id)), data);
    }

    @Transactional
    public ScimGroupResource patch(Scope scope, String id, JsonNode request, String ifMatch) {
        requireAvailable(scope, true);
        DirectoryGroup group = requireGroup(scope, id);
        DirectoryScimAppService.requireVersion(Long.toString(group.revision()), ifMatch);
        Set<String> before = Set.copyOf(members(scope, id));
        Set<String> referencedMembers = new HashSet<>();
        GroupData data = payload.patch(new GroupData(group.externalId(), group.displayName(), before),
                request, referencedMembers);
        validateMembers(scope, referencedMembers);
        return update(scope, group, before, data);
    }

    @Transactional
    public void delete(Scope scope, String id, String ifMatch) {
        requireAvailable(scope, true);
        DirectoryGroup group = requireGroup(scope, id);
        DirectoryScimAppService.requireVersion(Long.toString(group.revision()), ifMatch);
        groups.changeMembers(scope, id, Set.of(), Set.copyOf(members(scope, id)));
        groups.update(scope, id, null, true);
        record(scope, id, "DIRECTORY_GROUP_DELETED");
    }

    private ScimGroupResource update(Scope scope, DirectoryGroup group, Set<String> before, GroupData after) {
        DirectoryGroup updated = group;
        if (!before.equals(after.members()) || !group.displayName().equals(after.displayName())) {
            Set<String> added = new HashSet<>(after.members());
            added.removeAll(before);
            Set<String> removed = new HashSet<>(before);
            removed.removeAll(after.members());
            groups.changeMembers(scope, group.id(), added, removed);
            updated = groups.update(scope, group.id(), after.displayName(), false);
            record(scope, group.id(), "DIRECTORY_GROUP_UPDATED");
        }
        return resource(scope, updated, sorted(after.members()));
    }

    private boolean connectionAvailable(Scope scope, boolean write) {
        try {
            if (write) {
                connections.lockActiveScimConnection(scope.organizationId(), scope.connectionId());
            } else {
                connections.requireActiveScimConnection(scope.organizationId(), scope.connectionId());
            }
            return true;
        } catch (DomainConflictException | DomainNotFoundException ex) {
            return false;
        }
    }

    private void requireAvailable(Scope scope, boolean write) {
        if (!properties.isGroupsEnabled()) {
            throw new ScimProtocolException(HttpStatus.NOT_FOUND, "SCIM Groups are unavailable");
        }
        if (!connectionAvailable(scope, write)) {
            throw new ScimProtocolException(HttpStatus.FORBIDDEN, "Directory connection is unavailable");
        }
    }

    private DirectoryGroup requireGroup(Scope scope, String id) {
        return groups.find(scope, id).filter(group -> !group.deleted())
                .orElseThrow(() -> new ScimProtocolException(HttpStatus.NOT_FOUND, "SCIM group not found"));
    }

    private List<String> members(Scope scope, String id) {
        return groups.members(scope, List.of(id)).getOrDefault(id, List.of());
    }

    private void validateMembers(Scope scope, Set<String> ids) {
        if (!ids.isEmpty() && !groups.eligibleMembers(scope, ids).equals(ids)) {
            throw badRequest("invalidValue", "SCIM group member must be a provisioned User on this connection");
        }
    }

    private ScimGroupResource resource(Scope scope, DirectoryGroup group, List<String> members) {
        String location = "/api/v1/organizations/" + scope.organizationId()
                + "/directory-connections/" + scope.connectionId() + "/scim/v2/Groups/" + group.id();
        return new ScimGroupResource(List.of(ScimGroupResource.SCHEMA), group.id(), group.externalId(), group.displayName(),
                members == null ? null : members.stream().map(id -> new ScimGroupResource.Member(id, "User")).toList(),
                new ScimMeta("Group", group.createdAt().toString(), group.updatedAt().toString(), location, version(group)));
    }

    private String version(DirectoryGroup group) {
        return "\"" + group.revision() + "\"";
    }

    private List<String> sorted(Set<String> members) {
        return members.stream().sorted().toList();
    }

    private void record(Scope scope, String groupId, String action) {
        String actor = mapper.createObjectNode().put("actorType", "SCIM")
                .put("connectionId", scope.connectionId()).toString();
        audit.recordOrganizationAdministration(null, action, scope.organizationId(), groupId, requestIds.current(), actor);
    }

    public record Creation(ScimGroupResource resource, boolean created) {}
}
