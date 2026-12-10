# Acceptance summary: ownership, handover and departure

Status: 2026-12-03. Frozen source `fb172e779` (main after PR #1180 and #1189); follow-up fixes in
PR #1193 on `fix/handover-dialog-labels`.

## Delivered and merged

| Delivery | PR | Merge |
|---|---|---|
| Contract (specs, design, tasks) | #1060 | `40eaa69ec` |
| Delivery 1: TEAM member departure ends internal reads | #1134 | `06f23ee42` |
| Delivery 2a: exact addressing and compatibility (issue #1170, closed) | #1180 | `fa7d1e9df3` |
| Delivery 2b: handover request, completion transaction, UI | #1180 | `fa7d1e9df3` |
| Delivery 3: removal conversion, historical remediation | #1180 | `fa7d1e9df3` |
| Decision confirmation, maintainer permissions, archived-skill 500 | #1189 | `fb172e779` |
| Dialog labels, suite/publish/download responsibility | #1193 | open at time of writing |

## Requirement coverage

- REQ-HO-01..13: implemented, with concurrency tests on real PostgreSQL (7 + 1 cases) and an
  E2E flow covering start, inbox, confirm, accept, reject and cancel.
- REQ-DEP-01..10: implemented. REQ-DEP-03 now cancels automatic eligibility inside the responsibility
  change transaction instead of relying only on a later revision comparison.
- REQ-ADDR-01..08: implemented in 2a; inventory and compatibility matrix in `inventory-2a.md`.
- REQ-OWN-01..07: permission trace in `permission-trace.md`. Nine entry points fixed in #1193
  (suite candidate and reference SQL, bundle preview and progress, publish responsibility (owner access policy plus the pending
  conversion guard), presign expiry, install URL exact id, bundle final-draft re-check, SUPER_ADMIN download roles);
  no residuals remain.

## Verification evidence

| Gate | Result |
|---|---|
| CI on `fb172e779` (PR #1189 head) | 14 checks green: E2E 194, Server Unit 2170+, PostgreSQL 16/17, Web Node 22/24, riscv64 builds, DCO, CLA |
| Local domain tests | `SkillPublishServiceTest` 60, `SkillDownloadServiceTest` 27 |
| Local suite/bundle tests | 118 across 20 classes |
| Web unit tests | 329 files, 2056 tests |
| Browser acceptance on the frozen commit | 7 screenshots: inbox, accept confirmation, accepted, recipient detail, my skills, owner Sent tab, owner detail |
| Runtime permission proof | maintainer sees a namespace-owned PRIVATE skill in suite candidates; a non-maintainer member does not; an administrator does |

Screenshots and the HTML report live outside the repository at
`~/skillhub-local-reports/ownership-final-20261203/`; they contain local fixture accounts and are not
committed.

## Human retest steps

1. Start the stack with `SKILLHUB_HANDOVER_ENABLED=true` and publish a TEAM skill as the owner.
2. Hand it over from My Skills; open the recipient inbox and confirm the accept dialog shows
   "From <owner> / To <recipient>".
3. Accept, then open the skill detail: the author is the recipient, the handover panel and the
   promotion section load without a forbidden error.
4. Convert the skill to ARCHIVED before handover once more: the detail page must not return 500.

## Unverified or residual

- Same-slug handover cases (REQ-ADDR-04) are implemented but not exercised in the browser; they stay
  behind the 2a compatibility gate.
- Removal conversion was verified through unit and PostgreSQL tests, not through the browser.
- The three former weak regression rows now have direct assertions; see `regression-matrix.md`.

## Suggestions for #797 and #732

Both were left untouched and uncommented, as authorized. Suggestion: reference this delivery when
they next ask about skill ownership and handover, and use `permission-trace.md` as the starting
inventory instead of re-scanning `owner_id` reads.
