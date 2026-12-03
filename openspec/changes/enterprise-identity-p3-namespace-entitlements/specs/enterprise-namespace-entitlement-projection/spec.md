# Enterprise Namespace entitlement projection

## ADDED Requirements

### Requirement: Explicit mapping

The system SHALL require an Organization-authorized administrator to map one source-owned directory group to one existing TEAM Namespace and one Namespace role. A provisioned user, group name, email domain, or login SHALL NOT create a mapping implicitly.

#### Scenario: Unauthorized mapping mutation

- **WHEN** a MEMBER_ADMIN, LOGIN_SECRET_ADMIN, ORG_AUDITOR, or non-member attempts to create or change a mapping
- **THEN** the request is rejected and no mapping or grant changes

#### Scenario: Mapping targets an unsupported Namespace

- **WHEN** an administrator targets `@global`, a CATALOG Namespace, or a missing/inactive Namespace
- **THEN** the request is rejected with a structured validation error

#### Scenario: Administrator lacks target Namespace authority

- **WHEN** an authorized Organization administrator targets a TEAM Namespace where they are not an OWNER or ADMIN, or attempts to grant OWNER without being a Namespace OWNER
- **THEN** the request is rejected and no mapping or grant changes

#### Scenario: Mapping moves between Namespaces

- **WHEN** an administrator with authority over the current and target Namespaces changes a mapping to another TEAM Namespace
- **THEN** the current mapping is archived with its history preserved, its active source grants are revoked, and a replacement mapping requires a fresh preview before granting access

### Requirement: Capability and source isolation

The system SHALL accept only an active directory source with the required group and direct-membership capability. Mapping and grant identity SHALL use the source connection and stable external group ID. Data from another Organization or connection SHALL be inaccessible.

#### Scenario: Provider lacks group capability

- **WHEN** a source can read users but does not expose group and membership capability
- **THEN** mapping setup and preview are rejected with a safe capability error

#### Scenario: Cross-connection group ID

- **WHEN** a mapping or preview references a group ID owned by another connection
- **THEN** the request reveals no group data and changes no grants

### Requirement: Preview and apply

The system SHALL persist a preview containing the mapping revision, source revision, Namespace revision, exact ADD/UPDATE/REMOVE changes, and expiry. Apply SHALL verify those revisions and source status before applying the complete delta transactionally.

#### Scenario: Preview adds source grants

- **WHEN** a current mapping targets a group containing users without that source grant
- **THEN** preview lists each user, Namespace, role, mapping, and source as an ADD without changing Namespace membership

#### Scenario: Stale preview

- **WHEN** the source, mapping, Namespace, or local grant state changes before apply
- **THEN** apply returns a conflict, writes no partial changes, and asks the administrator to create a fresh preview

#### Scenario: Repeated apply

- **WHEN** an already applied run is applied again
- **THEN** the same result is returned without duplicate grants or audit entries only while the mapping, Namespace, source connection, and caller authority remain valid; otherwise the replay is rejected without changing grants

### Requirement: Source-aware revocation

The system SHALL revoke only source-owned grants that are no longer supported by an active mapping. Manual Namespace membership and grants from other active mappings SHALL remain effective.

#### Scenario: Directory member leaves a mapped group

- **WHEN** a P2 group edge is removed and a new preview is applied
- **THEN** only that mapping's source grant is removed. The user account, Organization membership, manual Namespace membership, and other source grants remain

#### Scenario: The last effective access is revoked

- **WHEN** a source grant is revoked and the user has no manual Namespace membership or other active source grant
- **THEN** pending handovers for that user in the Namespace are invalidated and the user's affected Skill responsibilities are registered for conversion in the same transaction

#### Scenario: Manual membership is removed while a source grant remains

- **WHEN** an administrator removes a manual Namespace membership but an active source grant still grants access
- **THEN** team-only automatic publication is revoked, while effective Namespace access, pending handovers, and Skill responsibilities remain unchanged

#### Scenario: Source is suspended

- **WHEN** the directory source is suspended
- **THEN** new entitlement previews and applies, including replays, are rejected while existing facts, grants, manual membership, and audit history remain available

#### Scenario: Mapping is suspended

- **WHEN** an administrator suspends a mapping
- **THEN** existing source grants and history remain available, new previews and applies are rejected, and the console does not present an older run as pending application

#### Scenario: Multiple sources grant the same user

- **WHEN** one source mapping is removed while another active mapping or manual membership still grants access
- **THEN** effective Namespace access remains and only the removed source grant is marked revoked

#### Scenario: Administrator removes a mapping

- **WHEN** an authorized administrator confirms removal of an active or suspended mapping
- **THEN** the mapping is archived, its active source grants are revoked immediately, other mappings and manual membership remain effective, and the exact revocations are retained in an applied run and audit history

#### Scenario: Administrator lacks authority to remove a mapping

- **WHEN** an Organization administrator who lacks the required authority over the mapping's current TEAM Namespace attempts to suspend or remove it
- **THEN** the request is rejected and the mapping and grants remain unchanged

### Requirement: Audit and no-change behavior

The system SHALL audit mapping changes, preview creation, application, conflicts, revocations, and no-change runs without storing credentials or upstream response bodies.

#### Scenario: Unchanged source

- **WHEN** the same mapping and source snapshot are reconciled again
- **THEN** the run is `NO_CHANGES`, no grant is duplicated, and no redundant grant-change audit is written

#### Scenario: Candidate list is bounded

- **WHEN** the selected directory sources or manageable Namespaces exceed the response candidate limit
- **THEN** the response returns no more than 200 candidates in that category and the corresponding truncation flag is true

#### Scenario: Read-only console

- **WHEN** a viewer can inspect the Organization's directory sources but lacks `MANAGE_NAMESPACE_ENTITLEMENTS`
- **THEN** mapping metadata remains readable, while user-level run history is returned only when the viewer is also an effective OWNER or ADMIN of the target Namespace or a platform super administrator; mutation actions remain unavailable

### Requirement: Effective participant parity

The system SHALL treat manual members and active source-granted users consistently for Skill responsibility operations, except for team-only automatic publication, which remains tied to manual membership.

#### Scenario: Source-granted user participates in handover

- **WHEN** a responsible source-granted user starts a voluntary handover, or a source-granted Namespace ADMIN or OWNER starts governance or recovery handover
- **THEN** the operation uses the same effective-role and active-member checks as a manually managed member

#### Scenario: Recipient search includes source grants

- **WHEN** an authorized user searches handover recipients
- **THEN** the paged result is the union of active manual members and active source-granted users, deduplicated by user with the highest effective role
