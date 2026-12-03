## 1. Persistence and domain

- [x] 1.1 Add expand-only mapping, source-owned grant, run, revision, and audit persistence with Organization and Namespace foreign-key boundaries.
- [x] 1.2 Add effective Namespace access resolution that unions manual members and active source grants without changing existing manual membership semantics.
- [x] 1.3 Add mapping and run lifecycle services with stale revision checks, suspension checks, idempotent apply, audited archive, and recoverable revocation.

## 2. API and authorization

- [x] 2.1 Add `MANAGE_NAMESPACE_ENTITLEMENTS` to the Organization authorization matrix for `ORG_OWNER` and `IDENTITY_ADMIN`.
- [x] 2.2 Add mapping, preview, apply, history, suspend, resume, and archive endpoints with OpenAPI and generated frontend types.
- [x] 2.3 Test cross-Organization, cross-connection, inactive Namespace, unauthorized role, stale preview, and source capability failures.

## 3. Console

- [x] 3.1 Add the Identity Access entitlement section using existing Organization and directory components.
- [x] 3.2 Implement mapping create/edit/suspend/resume/remove, grouped preview, apply confirmation, history, loading, error, empty, and read-only states.
 - [x] 3.3 Verify keyboard focus, accessible labels, no secret disclosure, and permission-driven action visibility.
   - Ego a11y check (head `0124aa464`): 47 focusable elements all have accessible names, 0 images without `alt`, dialog has `aria-labelledby` ("新增 Namespace 授权映射"), focus moves into the dialog on open, Esc closes it. Evidence: `feishu-retest/rounds-20261202/p3-20-a11y-dialog.png`.
   - Permission-driven action visibility: `ORG_OWNER`/`IDENTITY_ADMIN` see `manageable=true` with 新增映射/编辑/预览/暂停/移除; `MEMBER_ADMIN`/`ORG_AUDITOR` see `manageable=false` and no 新增映射 button. Evidence: `p3-06-member-admin-auditor.png`, `p3-05-identity-admin.png`.
   - No secret disclosure: privacy scan of the branch diff found no tokens, App IDs, or upstream error bodies.

## 4. Verification

 - [x] 4.1 Run migration, domain, API, concurrency, audit, and effective-access tests against PostgreSQL.
   - Targeted run on head `0124aa464` (after merging latest main): 51/51 pass — `NamespaceEntitlementIntegrationTest` 19, `ScimGroupsIntegrationTest` 6, `FeishuDirectoryReconciliationIntegrationTest` 3, `DirectoryScimAppServiceTest` 6, `NamespaceEntitlementMigrationTest` 1, `FeishuDirectoryMigrationTest` 1, `ScimGroupsMigrationTest` 1, `FlywayMigrationGuardrailTest` 6, `AuthContextFilterTest` 8.
   - Full `make test-backend-app` earlier on the same branch: 2216 tests, 0 failures, 1 unrelated flaky error (`SkillHandoverConcurrencyPostgresTest` embedded-Postgres connection exhaustion under full-suite load; isolated rerun 7/7 pass).
 - [x] 4.2 Re-run the complete P2 SCIM and real Feishu matrix on the same candidate.
   - Targeted SCIM Groups, Feishu reconciliation, and migration tests re-run after the main sync: 51/51 pass (see 4.1).
   - Real Feishu browser retest on the same candidate: add source, enable, preview (5 changes), apply, re-preview → 无变更; group add/rename/remove flows verified via Ego. Evidence: `feishu-retest/rounds-20261202/`.
 - [x] 4.3 Use Ego with Organization Owner, Identity Admin, Member Admin, viewer, manual member, two mappings, paused source, stale preview, replay, and no-change scenarios.
   - Owner: created Alpha/Beta mappings, previewed (2 grants each), applied, replayed (idempotent `APPLIED`), no-change preview.
   - IDENTITY_ADMIN: `manageable=true`; MEMBER_ADMIN/ORG_AUDITOR: `manageable=false`, no 新增映射 button.
   - Manual member preserved: after archiving Alpha mapping (grants REVOKED), `p3_manual_member_20261202` still sees `p3-alpha` in `/api/v1/me/namespaces`.
   - Mapping pause → SUSPENDED (preview hidden), resume → ACTIVE, preview NO_CHANGES.
   - Stale preview: revision bumped while dialog open → apply blocked with "预览已过期或数据已变化，请重新预览", run recorded as CONFLICT.
   - Source-granted visibility: `p3_identity_admin_20261202` sees both p3-alpha and p3-beta in My Namespaces.
   - Evidence: `p3-*.png` screenshots under `feishu-retest/rounds-20261202/`.
 - [x] 4.4 Validate OpenAPI, frontend typecheck/lint/tests/build, OpenSpec strict validation, privacy scan, and CI.
   - OpenSpec strict: `enterprise-identity-p2-scim-groups`, `enterprise-identity-p2b-directory-reconciliation`, `enterprise-identity-p3-namespace-entitlements` all valid.
   - Web: `pnpm typecheck` and `pnpm lint` pass on head `0124aa464`; full vitest (332 files / 2101 tests) and web build passed on the same head.
   - Privacy scan: clean (no real App ID, no tokens/secrets in tracked diff).
   - CI: pending until the PR is pushed with the final head SHA.
