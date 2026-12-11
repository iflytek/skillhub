# Let new maintainers update handed-over Skills

## Why

An accepted handover makes the Skill namespace-owned, so a slug-only upload by the new maintainer gets the
selection-required error (REQ-ADDR-05). From there, no client can send the selection:

- The Web publish page never sends `skillId` and offers no selection, so the upload fails.
- Token publishes with `skillId` are refused (`CliSkillAppService.publish`, `error.skill.access.denied`), so
  `skillhub publish --skill-id` (REQ-ADDR-02) can't be used.

Separately, a governance assignment of a namespace-owned Skill with no maintainer, the state that member removal
leaves (REQ-DEP-01), fails with `error.skill.handover.noResponsible`. Handover capabilities still offer GOVERNANCE,
and REQ-HO-01 and the `team-member-departure` spec allow it.

Found on v0.2.30 with `SKILLHUB_HANDOVER_ENABLED=true`.

## Scope

Implement the existing requirements for these three paths. The spec deltas only add scenarios.

## Non-goals

No change to who may publish or hand over, to token rules for handover (REQ-HO-09), or to slug-only resolution
(REQ-ADDR-03).
