## Purpose

Keep upstream directory groups and their direct user relationships in a connection-scoped inventory that can evolve independently of login and SkillHub authorization.

## ADDED Requirements

### Requirement: Connection-scoped SCIM Groups

The system SHALL expose SCIM Groups only when the Groups feature, the directory allowlist, and the authenticated Directory Connection permit the operation. Group discovery SHALL follow the same availability conditions. A valid client SHALL be able to create, list, read, replace, patch, and delete groups belonging to that connection.

#### Scenario: Groups disabled on an existing Users connection

- **WHEN** a valid client uses a connection with the Groups feature disabled
- **THEN** Group is omitted from discovery and a Groups request is rejected without changing data or affecting Users.

#### Scenario: Group ID from another directory connection

- **WHEN** a client requests a group owned by another connection within the same or another Organization
- **THEN** the request reveals no resource data and causes no writes.

#### Scenario: Administrator pauses and resumes directory sync from the organization page

- **WHEN** an identity administrator pauses an active Directory Connection
- **THEN** the organization page shows a resume action and SCIM rejects the connection's bearer while it is paused.
- **WHEN** the administrator resumes the same connection from the page
- **THEN** SCIM accepts the same bearer again and the existing group IDs, memberships, and resource versions are preserved.

#### Scenario: An administrator sets up a SCIM connection from directory sources

- **WHEN** a directory administrator selects SCIM in the organization's Identity Access directory-source workflow
- **THEN** the console identifies the connection as receiving updates from the identity provider and shows the complete connection URL and one-time token in the setup flow after creation. A later visit to the source list does not disclose the token.

### Requirement: Stable group identity and bounded reads

The system SHALL issue an immutable SCIM group ID and scope an optional client-supplied externalId to the connection. It SHALL provide stable, bounded database pagination for list reads and support displayName and externalId equality filters. Display names SHALL NOT be used as identity keys.

#### Scenario: Group rename and repeated delivery

- **WHEN** a client renames a group and then repeats a create for the same externalId
- **THEN** the server returns the existing group without reverting the rename or creating a second group.

#### Scenario: No externalId and equal display names

- **WHEN** a client creates two groups without externalId using the same display name
- **THEN** the server assigns two distinct group IDs.

#### Scenario: Filtered count without loading members

- **WHEN** a client requests Groups with an equality filter and count zero
- **THEN** the response reports the filtered total and contains no group resources.

### Requirement: Direct user membership

The system SHALL accept same-connection SCIM User IDs as direct members, allowing already-provisioned users whose platform account is not linked. It SHALL support membership add, replace, and filtered remove with bounded request bodies, members, and operation counts. It SHALL apply an entire PATCH atomically.

#### Scenario: Duplicate membership replay

- **WHEN** the same member is added repeatedly to the same group
- **THEN** exactly one membership edge exists and no version change occurs for a replay with no effective change.

#### Scenario: Removing selected members with a client-provided array

- **WHEN** a client uses remove on members and provides a member array
- **THEN** only members identified by that array are removed, including when no member matches, and a malformed value cannot clear the group.

#### Scenario: Invalid resource in a batch

- **WHEN** a batch contains a nested Group, an unknown User, a deprovisioned User, or a User belonging to another connection
- **THEN** the entire write is rejected with a SCIM error and the group and its edges remain unchanged.

### Requirement: Versioned lifecycle and auditable effects

The system SHALL return an ETag for a single group and reject stale If-Match on replace, patch, and delete. Successful changes SHALL store an audit record identifying the directory connection and affected resource without bearer credentials or raw payloads.

#### Scenario: Concurrent group changes with the same version

- **WHEN** two writers try to commit effective updates using the same current ETag
- **THEN** at most one succeeds and the other receives a precondition failure.

#### Scenario: Group removal and delayed replay

- **WHEN** a group is deleted and an old create with the same externalId is replayed
- **THEN** the group no longer appears in read or list results, its direct edges are removed, its ID is retained against reuse, and the stale replay is rejected.

#### Scenario: Source user lifecycle

- **WHEN** a directory user is suspended using active=false and later reactivated
- **THEN** the existing directory group edges are preserved.

#### Scenario: Directory user deletion

- **WHEN** a source user is deleted through SCIM
- **THEN** its direct group edges are removed atomically, affected group versions change, and no unrelated Organization or Namespace memberships are modified.

### Requirement: Directory facts do not grant SkillHub access

Group ingestion SHALL NOT create platform accounts, change login bindings, or directly grant or revoke Organization roles or Namespace access.

#### Scenario: Group named after a privileged role

- **WHEN** an upstream group has the same name as a SkillHub administrative role or Namespace
- **THEN** the name has no effect on any authorization decision.
