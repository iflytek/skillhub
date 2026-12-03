# Cross-scenario regression matrix (ownership, handover, departure)

Status: 2026-12-03. Coverage measured against `fb172e779`; the runtime rows were executed on a local
stack built from the same source plus the PR #1193 fixes.

Legend: full = direct assertions for the scenario's read and write sides; weak = read side asserted,
one side only inferred; gap = no test.

| Scenario | Covering tests | Assertion | Coverage |
|---|---|---|---|
| Normal member | `MySkillManagementPostgresTest.personalUploadListRequiresMembershipAndCountsOnlyTheAuthorsSkillsInThisNamespace`, `TeamAutoPublicationPostgresTest.acceptedSubmissionCapturesActualCapabilityCeiling` | Personal list returns only the author's skills in that namespace; authorised submit publishes after a safe scan, missing capability keeps PENDING_REVIEW | Full |
| Removed member: read but not write | `SkillQueryServiceTest.removedTeamOwnerLosesInternalReadsUntilRejoining`, `SkillDownloadServiceTest.removedTeamOwnerCannotDownloadInternalVersionsEvenOfPublicSkill`, `SkillGovernanceServiceTest.removedOwnerCannotChangeLifecycleAndDenialHasNoSideEffects`, `skill-detail.test.tsx` | Published public content stays readable; private, team-only, unpublished and hidden content denied for detail and download; lifecycle write denied with no side effect | Weak: write via a still-valid token through a real write endpoint, and post-denial state, are not asserted together |
| Disabled account | `AuthContextFilterTest.disabledSessionUser_shouldBlockProtectedMethodOnOtherwisePublicPath`, `ApiTokenAuthenticationFilterTest.shouldRejectDisabledUsers` | Disabled session and bearer token are rejected (401) while public GET falls back to anonymous | Weak: disabling an in-namespace owner and asserting no conversion, plus re-enable not restoring, is not asserted |
| Rejoin | `SkillOwnerAccessPolicyTest.removedTeamOwnerIsReadOnlyAndRejoiningRestoresMaintenance`, `formerOwnerHasNoMaintenanceRightAfterConversion`, `MySkillManagementPostgresTest.rejoinedOwnerDoesNotListARecordedSkillWhileTheConversionIsPending`, `SkillOwnershipConversionPostgresTest.pendingItemRestrictsTheRecordedUserEvenAfterRejoining` | Rejoin restores maintenance only when no pending conversion records the skill; a pending item keeps the list restricted; a converted skill is not regained | Full |
| Existing review | `TeamAutoPublicationPostgresTest.removalDuringScanBlocksApprovalAndRevocationDoesNotWithdrawPublishedVersion`, `ReviewServiceTest.removedOwnerCannotWithdrawExistingPendingReview`, `existingReviewCanStillBeApprovedByNamespaceAdminAfterOwnerRemoval` | Removal during a scan leaves the new version pending and the pointer unchanged; the submitter cannot withdraw; a namespace admin can still approve | Full |
| Administrator | `LabelPermissionCheckerTest.realMembershipPolicyRevokesRemovedOwnerButPreservesAdminAndRejoinedOwner`, `ReviewServiceTest` admin case, `TeamAutoPublicationPostgresTest.platformAdminRemovalRevokesAndHandsOffInFlightTask`, `skill-detail.test.tsx` platform admin revocation | Removed owner loses label maintenance; namespace ADMIN and SUPER_ADMIN keep their own authority; removal hands the task to a human with an audit record | Full |
| Cross namespace | `MySkillManagementPostgresTest.ownerWhoLeftATeamListsOnlyItsPublicPublishedSkillsAndNoPendingWork` | A user with no membership in A and ownership in B lists A's public published skills, B's private skills and GLOBAL private skills, and no A pending work | Weak: the write side (still able to write B's skills after leaving A) is not asserted |

Totals: full 4, weak 3, gap 0.

## Runtime rows executed for this delivery

| Check | Result |
|---|---|
| Handover accept moves responsibility, detail page reads as the recipient | Pass (screenshot a3/a4) |
| Promotion state and revocation history for the new maintainer | 200 / 200 (previously 403) |
| Archived skill detail after handover (previously 500) | 200, status ARCHIVED |
| Suite member candidates include a namespace-owned PRIVATE skill for its maintainer | Pass |
| Suite member candidates exclude it for a non-maintainer member | Pass |
| Suite member candidates include it for the namespace administrator | Pass (expected) |

Weak rows are candidates for a follow-up test: a departed owner's still-valid token through a real
write endpoint, and the cross-namespace write side.
