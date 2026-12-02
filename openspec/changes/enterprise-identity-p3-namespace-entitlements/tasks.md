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
- [ ] 3.3 Verify keyboard focus, accessible labels, no secret disclosure, and permission-driven action visibility.

## 4. Verification

- [ ] 4.1 Run migration, domain, API, concurrency, audit, and effective-access tests against PostgreSQL.
- [ ] 4.2 Re-run the complete P2 SCIM and real Feishu matrix on the same candidate.
- [ ] 4.3 Use Ego with Organization Owner, Identity Admin, Member Admin, viewer, manual member, two mappings, paused source, stale preview, replay, and no-change scenarios.
- [ ] 4.4 Validate OpenAPI, frontend typecheck/lint/tests/build, OpenSpec strict validation, privacy scan, and CI.
