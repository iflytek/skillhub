package com.iflytek.skillhub.domain.organization;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public interface DirectoryGroupRepository {

    record Scope(String organizationId, String connectionId) {}

    record Filter(String externalId, String displayName) {}

    record Page(long total, List<DirectoryGroup> groups) {}

    Optional<DirectoryGroup> find(Scope scope, String id);

    Optional<DirectoryGroup> findByExternalId(Scope scope, String externalId);

    Page list(Scope scope, Filter filter, int offset, int count);

    Map<String, List<String>> members(Scope scope, Collection<String> groupIds);

    Set<String> eligibleMembers(Scope scope, Set<String> membershipIds);

    /** Check live ownership or binding evidence and serialize grant writes with member transitions. */
    List<String> ldapProjectionMembers(Scope scope, String groupId, boolean lock);

    DirectoryGroup insert(Scope scope, String id, String externalId, String displayName);

    DirectoryGroup update(Scope scope, String id, String displayName, boolean delete);

    void changeMembers(Scope scope, String groupId, Set<String> added, Set<String> removed);

    void removeUserFromGroups(Scope scope, String membershipId);
}
