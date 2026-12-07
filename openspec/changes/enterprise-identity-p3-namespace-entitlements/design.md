# P3 design

## Flow

```text
SCIM / Feishu provider
  -> normalized DirectoryGroup + DirectoryGroupMember facts
  -> explicit Organization entitlement mapping
  -> persisted preview snapshot
  -> source-owned grant projection
  -> effective Namespace authorization
```

The adapter boundary follows Casdoor's `SyncerProvider`. Provider implementations expose connection test, users, groups, and membership capabilities independently. They normalize stable external IDs and safe display fields. They never create Platform Accounts, Organization roles, Namespace roles, or account links.

The account-linking boundary follows Casdoor's `ThirdPartyLink`. Linking an external identity to a Platform Account is an authentication workflow. A group membership is a directory fact. An entitlement mapping is an Organization policy. These relations have separate lifecycle and audit events.

## Permission

Add `MANAGE_NAMESPACE_ENTITLEMENTS` to the Organization administrative action matrix. `ORG_OWNER` and `IDENTITY_ADMIN` may manage mappings. `MEMBER_ADMIN` may manage Organization members but cannot change external entitlement policy. `LOGIN_SECRET_ADMIN` and `ORG_AUDITOR` may not mutate mappings.

An Organization administrator must also have OWNER or ADMIN authority on the target TEAM Namespace; granting the Namespace OWNER role requires Namespace OWNER authority. A platform SUPER_ADMIN may bypass both checks. This prevents an Organization role from becoming an implicit path to arbitrary Namespace privilege.

## Persistence

Add expand-only tables for:

- Mapping: Organization, directory connection, external group ID, Namespace ID, Namespace role, status, revision, actor and timestamps.
- Grant: Organization, mapping, directory connection, external group ID, Namespace ID, user ID, role, status, revision and timestamps.
- Run: mapping revision, source revision, Namespace revision, status, snapshot, changes, error code, timestamps.

Manual `namespace_member` rows remain untouched. Effective access is the union of manual membership and active source grants. A source grant is removed only when its mapping no longer contains the user and no other active source grant or manual membership requires the Namespace membership.

Source-derived access is visible through entitlement previews and history, not as a synthetic `namespace_member` row. The manual Namespace member page therefore continues to show only manually managed membership. This prevents a directory reconciliation from creating user-owned manual grants that survive after the source mapping is removed.

Team automatic publication remains a manual-membership capability. A source-owned Namespace grant may authorize ordinary Namespace work, but it does not inherit or create `team_auto_publication_grant_id`. This keeps an organization directory policy from silently changing the review bypass used for team-only publication.

## Preview and apply

Preview reads a complete current P2 snapshot and records the mapping revision, source revision, Namespace state, and exact delta. Apply locks the mapping and Namespace, rechecks all revisions and source status, rejects stale or suspended runs without partial writes, and applies the delta transactionally. Applying an already applied run is idempotent. Repeating an unchanged read creates a `NO_CHANGES` run without duplicate grants or audit entries.

A provisioned SCIM member can appear in a preview before they have a platform account. The approval identifies the organization membership, source group, mapping and target role. This follows the distinction between direct and group-derived assignments in [Casdoor's role model](https://github.com/casdoor/casdoor/blob/master/object/role.go). An applied approval for an unlinked member is pending. When the authenticated identity binds to that same membership, the server checks the current directory and mapping relationships and creates the source grant before the first session accesses protected resources. Subsequent reconciliation uses the ordinary grant lifecycle.

Employee details distinguish an applied approval awaiting first sign-in from the employee's effective role. The approval tracks the specific group edge and the membership and directory connection authority versions. V142 carries a current approval forward on a profile-only update or a credential rotation while the source remains active. It leaves stale approvals stale. Suspension, deprovisioning, and removal of the group edge require a fresh approval even if the previous relationship is later restored.

## Mapping lifecycle

`ACTIVE` mappings participate in preview and apply. `SUSPENDED` mappings retain their existing source grants and history but reject new previews and applies. A suspended mapping does not surface an older run as `PENDING_APPLY`; only an active mapping can request a fresh preview after its revision changes. Removing an active or suspended mapping changes it to `ARCHIVED`, immediately revokes all grants still owned by that mapping, and appends an applied removal run with the exact revocations. Archived mappings remain readable in history. Creating the same source group and Namespace mapping again reactivates the archived row and requires a fresh preview before grants are recreated.

Every mutation requires both Organization authority and authority over the current or target TEAM Namespace. Changing a mapping to another Namespace preserves audit history by archiving the current mapping, revoking only its active source grants, and creating or reactivating the explicit mapping for the target Namespace. The replacement requires a fresh preview before it grants access. Suspending or removing an OWNER-role mapping requires Namespace OWNER authority.

## UI and API

The Organization Identity Access page adds an entitlement section under directory sources. It lists mappings, supports create/edit/suspend/resume/remove, shows preview and apply actions, and provides source-scoped history. Removal requires explicit confirmation and explains its revocation impact. Read-only viewers can inspect authorized mappings and history without mutation actions. The UI uses the existing Organization authorization response and shared dialog, table, status, and error components.

## Rollback

Before rolling back the application version, archive active or suspended mappings that must no longer grant access. Archiving revokes only that mapping's source-owned grants immediately and preserves mappings, grants, runs, and audit records for inspection. Manual Namespace membership is never removed by rollback. There is no down migration.

The console intentionally returns at most 200 group candidates and 200 Namespace candidates per response, not 200 per directory connection. The response exposes `candidateLimit`, `groupCandidatesTruncated`, and `namespaceCandidatesTruncated` so the UI can disclose the bound instead of silently hiding candidates. Existing mappings are always returned and are not subject to the candidate limit.
