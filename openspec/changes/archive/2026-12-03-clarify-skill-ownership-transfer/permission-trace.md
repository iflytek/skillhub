# Client and suite binding permission trace (REQ-OWN-01 to REQ-OWN-07)

Status: 2026-12-03, read-only analysis against `fb172e779` plus the PR #1193 fixes.
Scope: client-facing entry points (install, download, install records, CLI) and suite binding
entry points. Exact addressing and owner reads are covered by `inventory-2a.md` and are not repeated
here.

## Contract applied

- REQ-OWN-02 is replaced by REQ-DEP-01: leaving a TEAM namespace ends internal reads immediately.
- REQ-OWN-04 is read with REQ-DEP-09: rejoining does not restore responsibility a pending removal
  conversion took away.
- REQ-OWN-01 keeps content, addressing and history; new removals convert per REQ-DEP-02/08.
- REQ-OWN-07's read-only message is replaced by REQ-DEP-06.

## Client and download entries

| ID | Entry | File:line | REQ-OWN | Status |
|---|---|---|---|---|
| C1 | Session/Token identity and membership context | `AuthContextFilter`, `RouteSecurityPolicyRegistry` | 02,03,04,06 | Meets |
| C2 | Portal/CLI `resolve`, space skill listing | `SkillController:429`, `CliSkillController:60`, `SkillQueryService:797` | 01,02,04,06 | Meets |
| C3 | Latest/version/Tag download and file listing | `SkillController:305..505`, `SkillDownloadService:107..401` | 01,02,04,06 | Meets |
| C4 | ClawHub compat resolve/download | `ClawHubCompatController:60..86` | 01,02,06 | Meets |
| C5 | Install/upgrade plan `downloadUrl` carries the exact skill id | `SkillQueryService:803`, `SkillQueryService:845` | 01,02 | Fixed in #1193 (URL appends `?skillId=`) |
| C6 | Presigned link lifetime ignored configuration | `SkillDownloadService:227` | 02,04 | Fixed in #1193 (passes `null`) |
| C7 | GitHub repository install plan | `GithubRepositoryInstallController:28` | 01,02,04,06 | Meets |
| C8 | Download counts, plan records, local inventory | `SkillDownloadService:189`, `SkillSuiteAppService:210` | 01,02,03 | Meets |
| C9 | Review attachment package | `ReviewController:245`, `ReviewPermissionChecker:52` | 02,05,06 | Meets |
| C10 | CLI publish / sync push target selection | `SkillPublishService:1274`, `SkillResponsibilityResolver:50` | 03,04,05 | Fixed in #1193 (resolver also applies REQ-DEP-09) |
| C11 | GitHub conflict `bind-skill` | `GithubTeamSourceController:80` | 03,06 | Meets |

## Suite binding entries

| ID | Entry | File:line | REQ-OWN | Status |
|---|---|---|---|---|
| S1 | Suite read/versions, member state | `SkillSuiteQueryService:98`, `SkillSuiteMemberStateResolver:45` | 01,02,06 | Meets |
| S2 | Suite install-plan first and replay | `SkillSuiteAppService:198..326` | 01,02,04,06 | Meets |
| S3 | Suite member candidates | `SkillSuiteCandidateQueryRepository:71` | 02,04,06 | Fixed in #1193 (maintainer branch) |
| S4 | Skill suite memberships / sibling references | `SkillSuiteReferenceQueryRepository:178..186` | 02,04,06 | Fixed in #1193 (maintainer branch ×3) |
| S5 | Suite create/version/entry binding | `SkillSuiteDraftService:140..261` | 01,02,03,06 | Meets |
| S6 | Suite submit/publish/review re-check | `SkillSuiteLifecycleService:86..140` | 01,03,05,06 | Meets |
| S7 | Bundle REFERENCE member preview/confirm | `SkillSuiteBundlePreviewPlanner:459`, `SkillSuiteBundleMemberExecutionService:125` | 02,03,04,06 | Meets |
| S8 | Bundle PACKAGE member over an existing skill | `SkillSuiteBundlePreviewPlanner:491` | 02,03,04,06 | Fixed in #1193 (responsibility) |
| S9 | Bundle member wait / private confirm | `SkillSuiteBundleMemberProgressService:180` | 03,04,05,06 | Fixed in #1193 (responsibility) |
| S10 | Bundle operations query/cancel/retry | `SkillSuiteBundleOperationAuthorizationPolicy:15` | 02,03,05,06 | Meets |
| S11 | Bundle final draft creation binding | `SkillSuiteBundleDraftCreationService:96` | 02,03,06 | Fixed in #1193 (re-resolves every member as the acting user before creating the draft) |
| S12 | SUPER_ADMIN suite plan then member download | `SkillSuiteAppService:310`, `SkillDownloadService:368` | 06 | Fixed in #1193 (download passes platform roles) |
| S13 | Bundle staged cleanup / archive | `SkillSuiteBundleStagedCleanupService`, `SkillSuiteBundleArchiveService` | 02,03 | Meets |

## Totals

Meets 18, fixed in #1193 9, residual 0.

## Residual remediation

None. The previously recorded C5, S11 and S12 deviations were fixed together with the responsibility
checks; see the PR that follows #1189 for the exact commits.
