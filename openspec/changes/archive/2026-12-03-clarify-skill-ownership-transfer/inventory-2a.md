# Delivery 2a inventory: exact addressing and owner reads

Status: first pass, 2026-11-30, against `main@06f23ee42`.
Owner: delivery 2a (issue #1170, contract in this change, tracking issue #1153).

This document is the call-site inventory and the compatibility matrix required by 2a. It
records what must change before ownership can move between people (2b), and what only needs a
retest. It does not decide product rules; those stay in the specs.

## Method

Scanned the production sources (tests excluded) for three surfaces:

| Surface | Command | Hits |
|---|---|---|
| Slug resolution consumers | `SkillSlugResolutionService` | 32 lines / 9 files |
| Repository slug lookups | `findByNamespaceIdAndSlug`, `findByNamespaceIdAndSlugAndOwnerId`, `findBySlug(`, `findByNamespaceSlugAndSlug` | 86 lines / 46 files |
| Owner reads | `getOwnerId()` | 64 lines / 30 files |

Most repository hits are not Skill lookups: namespace, organization, label and suite slugs share
the same names. After removing those, the Skill-specific surface is:

| Surface | Lines | Files |
|---|---|---|
| Skill slug lookups (definition + callers) | 30 | 12 |
| Slug resolution consumers | 9 `resolve(...)` calls | 8 files |
| Owner reads | 64 | 30 |

Classification rules used below:

- **must change** — resolves a specific Skill from `namespace + slug` on a request path, or makes an
  authorization decision from `ownerId`. 2a adds the optional `skillId` or migrates the read to the
  responsibility resolver.
- **retest only** — bootstrap, sync ingestion, search projection, notification, audit and display
  paths that never choose a record among same-slug candidates, or that only read the owner for
  attribution.
- **out of scope** — namespace, organization, label and suite slugs; authoring drafts.

## A. Slug resolution consumers (`SkillSlugResolutionService.resolve`)

| # | Caller | Entry | Classification |
|---|---|---|---|
| A1 | `SkillQueryService` (`resolveVersion`, `:763`) | `GET` skill detail / resolve / versions | **must change** |
| A2 | `SkillDownloadService` (`:319`) | download routes | **must change** |
| A3 | `SkillTagService` (`:133`) | skill tag routes | **must change** |
| A4 | `SkillLabelAppService` (`:154`) | skill label routes | **must change** |
| A5 | `SkillLifecycleAppService` (`:298`) | archive / restore / hide routes | **must change** |
| A6 | `SkillVisibilityAppService` (`:40`, `:61`) | visibility change routes | **must change** |
| A7 | `SkillReportController` (`:65`) | report a skill | **must change** |
| A8 | `CompatSkillLookupService` (`:128`) | ClawHub-compatible API | **must change** (same resolver, compatibility preference) |

The resolver itself (`SkillSlugResolutionService`, 42 lines) is the single place that applies
`Preference` and the legacy tie-break. 2a extends it rather than duplicating the rule:

- add an optional `skillId` argument; when present, load that record and verify namespace/slug
  match and caller rights (REQ-ADDR-02);
- keep the existing behaviour when `skillId` is absent (REQ-ADDR-03);
- raise a `selection_required` error only when the legacy rule cannot decide, and outside the
  upload case only for genuine ambiguity (REQ-ADDR-08).

## B. Skill slug lookups in repositories

Skill-specific surface, by file. `SkillRepository` (domain) and `JpaSkillRepositoryAdapter` /
`SkillJpaRepository` (infra) only define and delegate the queries; they change only to add an
`findById`-based guard if needed.

| # | File:line | Lookup | Classification |
|---|---|---|---|
| B1 | `SkillRepository:17,19,29,30` | interface declarations | retest only (no behaviour) |
| B2 | `JpaSkillRepositoryAdapter:51,61,111,116` | delegates | retest only |
| B3 | `SkillJpaRepository:63,65,92,95` | JPA queries | retest only |
| B4 | `SkillSlugResolutionService:29` | `findByNamespaceIdAndSlug` | **must change** (accepts `skillId`) |
| B5 | `SkillPublishService:288`, `:698`, `:749` | upload target selection | **must change** (REQ-ADDR-05) |
| B6 | `SkillDeleteAppService:95,108` | delete by namespace + slug | **must change** |
| B7 | `SkillAvatarAppService:624,644` | avatar by namespace + slug (+owner) | **must change** |
| B8 | `ReviewService:275` | same-slug check on submit | retest only (no record selection) |
| B9 | `PromotionService:333` | same-slug check on promotion | retest only |
| B10 | `TeamAutoPublicationService:231` | same-slug check on auto-publish | retest only |
| B11 | `BuiltinSkillInitializer:297,329,375` | bootstrap lookup | retest only (system-owned) |
| B12 | `CompatSkillLookupService:53` | global compat lookup by slug only | **must change** (REQ-ADDR-08 public download case) |

Excluded (not Skill slugs, recorded so the next pass does not re-open them): namespace lookups in
`NamespaceService`, `NamespaceInvitationService`, `PersonalNamespaceProvisioningService`,
`BootstrapAdminInitializer`, `LocalDevDataInitializer`, `EnterpriseLoginDiscoveryService`,
`GithubSourceIgnoreAppService`, `GithubTeamSourceAppService`, `MySkillAppService`,
`RecommendationDefaults`, `SkillReportController:63`, `SkillLifecycleAppService:296`,
`SkillLabelAppService:152`, `SkillVisibilityAppService:38,59`, `SkillSuiteAppService`,
`SkillSuiteLabelAppService`, `SkillSuiteBundle*`, `SkillDraftService:98`,
`SkillDownloadService:290`, `SkillQueryService:753`, `SkillTagService:128`;
organization lookups in `OrganizationRepository`, `JpaOrganizationRepositoryAdapter`,
`OrganizationSpringDataRepository`, `PlatformOrganizationCreateAppService`; label lookups in
`LabelDefinitionRepository`, `LabelDefinitionJpaRepository`, `BuiltinSkillPublicationService`;
suite lookups in `SkillSuiteRepository`, `SkillSuiteDraftService`, `SkillSuiteQueryService`.

## C. Owner reads

### C1. Authorization decisions — migrate to the responsibility resolver

These compare `skill.ownerId` with the actor to grant or deny something. After 2a they must ask the
responsibility resolver (owner for user-owned; maintainer for namespace-owned, while a member), not
the raw column.

| # | File:line | Use |
|---|---|---|
| C1-1 | `SkillOwnerAccessPolicy:32,49` | owner read access (delivery-1 rule) |
| C1-2 | `VisibilityChecker:60` | `canReadAsOwner` |
| C1-3 | `ReviewPermissionChecker:41` | submitter self-review |
| C1-4 | `TeamAutoPublicationPolicy:50`, `TeamAutoPublicationService:174` | auto-approval eligibility |
| C1-5 | `SkillGovernanceService:407` | governance manage |
| C1-6 | `SkillPublishService:290,723,1226` | same-slug / manage / update |
| C1-7 | `SkillReviewSubmitService:213` | submit for review |
| C1-8 | `SkillVisibilityService:88` | visibility change |
| C1-9 | `LabelPermissionChecker:44` | label manage |
| C1-10 | `SkillReportService:67` | owner cannot report own skill |
| C1-11 | `PromotionService:339,350,444`, `PromotionRevocationService:169,188` | promotion source/target responsibility |
| C1-12 | `SkillDeleteAppService:192` | delete permission |
| C1-13 | `ReviewSkillDetailAppService:218` | review file access |
| C1-14 | `SecurityScanRetryAppService:113` | retry scan |
| C1-15 | `SkillAvatarAppService:350,674` | avatar manage |
| C1-16 | `SkillLifecycleAppService:291` | lifecycle actions |
| C1-17 | `JpaMySkillQueryRepository:262` | My Skills ownership filter |
| C1-18 | `SkillSuiteBundleMemberProgressService:180`, `SkillSuiteBundlePreviewPlanner:491` | bundle member access |
| C1-19 | `NotificationEventListener:61` | publisher-vs-owner notification split (decide in 2b) |

### C2. Display, projection and attribution — retest only

`SkillQueryService:268,277,633`; `SkillSearchAppService:279,295,309`; `ClawHubRegistryFacade:102`;
`ReviewSkillDetailAppService:132,312`; `SkillAvatarAppService:158,159,594`;
`JpaMySkillQueryRepository:183,295,296,297`; `PostgresSearchRebuildService:318`;
`SkillSearchDocumentEntity:101`; `RecommendationDefaults:35`; `SkillTagService:61`;
`Skill.java:137` (accessor).

Attribution must stay with the original publisher after a handover (REQ-OM-03), so these keep
reading the stored column; the risk is a later handover silently changing a display name, which the
retest covers.

### C3. Out of scope — authoring drafts

`SkillDraftService:477`, `ValidationRunService:310`, `SkillDraft.java:136`: drafts belong to the
authoring model, not to Skill ownership.

## D. Compatibility matrix

Historical data and existing clients, exercised against the 2a build.

| # | Case | Expected |
|---|---|---|
| D1 | Slug-only detail/download by the personal owner, one same-slug record | Same record as before 2a (REQ-ADDR-03) |
| D2 | Slug-only request where a published record and an unpublished same-slug record coexist | Published record wins, as today; no selection error |
| D3 | Public download with private same-slug records present | Anonymous caller resolves the public record, no error (REQ-ADDR-08) |
| D4 | Genuine ambiguity (two records the caller may read) | `selection_required`, candidates limited to readable records |
| D5 | `skillId` present + caller has no rights | Denied, no record disclosed (REQ-ADDR-02) |
| D6 | `skillId` present + namespace/slug mismatch | Denied / not found, no fallback to slug |
| D7 | Web keeps the selected record across navigation (REQ-ADDR-07) | Selection survives route/query changes |
| D8 | REQ-ADDR-05: maintainer of record 202 with no personal record, slug-only upload | `selection_required` listing 202; nothing created or updated |
| D9 | Old CLI update after a handover (REQ-ADDR-06) | Reaches the same record as before |
| D10 | Removed user calling an old link | Denied by REQ-DEP-01 (agreed authorization change, not a compatibility break) |

### D.1 Results (2026-12-01, local stack, `feat/2a-responsibility`)

Data: namespace `dupdemo` (TEAM, members u-a/u-b OWNER, u-c/u-d MEMBER), Skills `demo`
(101 u-a PUBLIC 1.0.0/1.1.0, 102 u-b PRIVATE 2.0.0, 103 u-c unpublished draft), `solo`
(104 u-a PUBLIC), `demo2` (105 u-b PUBLIC, 106 u-c PUBLIC), `handover` (107 NAMESPACE,
maintainer u-b, PUBLISHED 1.0.0). Requests use the local profile's `X-Mock-User-Id` header.

| # | Observed | Result |
|---|---|---|
| D1 | `GET /api/web/skills/dupdemo/solo` as u-a → 200, `data.id=104` | pass |
| D2 | `GET .../demo` as u-a → 200, `data.id=101`, headline PUBLISHED | pass |
| D3 | anonymous `.../demo` and `.../solo` → 200; old CLI installed `demo` and received `Demo 1001`, not the private record | pass |
| D4 | `GET .../demo2` as u-a → 409, list `105, 106`; no private record disclosed | pass |
| D5 | anonymous `GET .../demo?skillId=102` → 403 | pass |
| D6 | `GET .../solo?skillId=105` as u-a → 404 (`Skill not found: solo`), no fallback to 104 | pass |
| D7 | `/space/dupdemo/demo?skillId=101` switch 1.0.0 → 1.1.0 and open compare → `/compare?from=1.1.0&to=1.0.0&skillId=101`, content from record 101 | pass |
| D8 | u-b slug-only publish of `handover` → 409 `Cannot tell which Skill handover means here; choose one of: 107`; Skill and version counts unchanged | pass |
| D8b | u-b publish with `skillId=107` → 200, new version on record 107 | pass |
| D9 | main-branch CLI (built from `main`, no `skillId`) installed `dupdemo/solo`; slug-only publish by the owner updated record 104 with the record count unchanged | pass |
| D10 | u-d removed from the namespace → `GET .../demo?skillId=102` 403, public `solo` still 200 | pass |

Notes:

- D6 changed from 400 to 404 in this pass: an explicit id that does not carry the requested
  namespace/slug is an unknown resource, not a validation error. Slug-only misses keep the
  historical 400 for old clients.
- D8 previously failed because the upload path raised the generic name conflict before the
  responsibility/selection check. `SkillPublishService` now skips the conflict for the explicitly
  selected id, selects a record the caller owns or maintains, and raises `selection_required`
  (409) when a slug-only upload would otherwise touch a namespace-owned record without a
  personal one.
- Fixtures were synthetic; no production data was used.

## E. Decisions to fix in this delivery

| Item | Proposal | Why |
|---|---|---|
| `selection_required` transport | HTTP `409` with a typed error code carrying candidate IDs | Design suggests 409; 400 collides with validation errors |
| Where the inventory lives | this file, kept up to date by the 2a PRs | tasks.md asks for it as a delivery artifact |
| Schema in 2a or 2b | 2a, additive only: `ownership_type`, `maintainer_id`, `ownership_revision` on `skill`; no backfill | the responsibility resolver needs the columns to read |
| Migration order | columns first, resolver second, call sites third | keeps every commit deployable |

## F. Next slices after this inventory

1. Resolver: optional `skillId` + `selection_required` (A1-A8 callers pass it through).
2. Upload target selection (B5).
3. Responsibility resolver + additive schema, migrating C1 (C1-19 decided with 2b).
4. Web and CLI carry `skillId`; regenerate OpenAPI types.
5. Populated-data and legacy-client validation (D1-D10), with maintainer help.
