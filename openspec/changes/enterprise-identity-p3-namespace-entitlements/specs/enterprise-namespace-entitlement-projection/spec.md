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

#### Scenario: Administrator prepares access before an employee's first sign-in

- **WHEN** a direct SCIM group member has been provisioned but has no linked platform account
- **THEN** the preview identifies the employee by organization membership and shows the target role. Applying the preview records approval for that member, mapping and role. The approval confers no access until the employee authenticates.

- **WHEN** an administrator inspects the employee after apply and before the first sign-in
- **THEN** employee access shows the approved role as awaiting first sign-in. The effective role still reflects only existing grants.

- **WHEN** the employee completes the authorized OIDC first sign-in for that same membership and the approved directory and mapping relationships still hold
- **THEN** the first session can use the approved Namespace role, including reading a published `NAMESPACE_ONLY` Skill as a MEMBER. A subsequent sign-in requires no further application and does not duplicate the grant.

- **WHEN** SCIM updates the employee's display name or rotates the connection credential after approval while the same member and connection remain enabled
- **THEN** the existing approval remains valid for the registered identity on first sign-in.

#### Scenario: First sign-in has no applicable approval

- **WHEN** the member was only previewed, was added after approval, or no longer belongs to the approved group or active mapping
- **THEN** first sign-in confers no role from that mapping. Other independently authorized access follows its existing rules.

- **WHEN** the employee leaves and rejoins the group, or the employee or directory connection is suspended and later reactivated before first sign-in
- **THEN** the previous approval cannot grant access. An administrator must preview and apply a new approval.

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
- **THEN** mappings and history are readable according to existing view permissions, while create, edit, suspend, resume, remove, preview, and apply actions are unavailable
