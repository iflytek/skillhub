# P3 Namespace entitlement projection

## Why

P2 now records verified directory users, groups, and direct membership edges. Those facts deliberately do not grant SkillHub access. Organizations need an explicit, reviewable way to project a directory group into an existing TEAM Namespace role while preserving manual membership and grants.

## Scope

This change adds Organization-managed Group-to-Namespace role mappings, preview and apply runs, source-owned grants, recoverable revocation, and audit history. An administrator can approve a provisioned SCIM group member before the member has a platform account. When the employee confirms the registered OIDC identity on first sign-in, SkillHub activates any still-valid approvals for that membership.

## Casdoor reference

Casdoor's `SyncerProvider` is used as a boundary reference. A provider converts a vendor source into normalized users, groups, and memberships. SkillHub keeps those facts behind `DirectoryConnection` and does not let a provider decide platform authorization. Casdoor's `ThirdPartyLink` is a separate account-association relation. SkillHub preserves the same separation by keeping identity linking outside entitlement projection.

Casdoor's Lark implementation also demonstrates capability-specific provider methods. P3 uses direct memberships from SCIM Groups and from the verified Feishu ordinary-group source. A provider must expose groups and their direct members to participate in Namespace projection.

## Product result

An `ORG_OWNER` or `IDENTITY_ADMIN` configures a mapping from a directory group to an existing TEAM Namespace and one Namespace role. The administrator previews the exact grant/revoke delta, applies it, and can inspect history. Suspending preserves existing grants and history while blocking future projection. Removing a mapping archives it and immediately revokes only that mapping's source-owned grants; manual Namespace membership and grants from other mappings remain intact.

## Out of scope

- SAML, CAS, LDAP, or other authentication protocols.
- Automatic Organization or Namespace creation.
- Implicit authorization from a provisioned user, login, email domain, or group name.
- Nested groups, department expansion, and vendor connectors beyond the verified P2 Feishu source.
