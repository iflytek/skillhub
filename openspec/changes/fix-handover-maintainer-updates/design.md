# Design

## 1. Web publish selects the record

- The selection-required error also returns the candidate Skill IDs as data (today they are only in the message
  text). The change is additive; the message stays.
- On that error, the publish page lists the candidates the user may update and resubmits with the chosen `skillId`.
  It never picks one itself (REQ-ADDR-05).
- An update started from a Skill (detail page or My Skills) passes that Skill's `skillId` from the start
  (REQ-ADDR-07).

## 2. Token publishes accept `skillId`

- `CliSkillAppService.publish` drops the blanket refusal. A Token publish with `skillId` goes through the existing
  candidate path with the selected record, the Token's capabilities and the usual permission checks (REQ-ADDR-02:
  knowing an ID grants nothing).
- The CLI already sends `--skill-id`; no CLI change.

## 3. Governance without a maintainer

- `SkillHandoverService.start` requires a responsible user for VOLUNTARY and RECOVERY only. For GOVERNANCE on a
  namespace-owned Skill, "no maintainer" is valid and the recipient check against the responsible user is skipped.
- Completion already handles a missing previous responsible user.

## Questions for maintainers

1. Was the Token `skillId` refusal a deliberate boundary? If so, which Token rule should allow updating an exact
   record?
2. Should the candidate IDs go in the error `data`, or should the Web derive them from the user's maintained Skills?

## Verification

Unit and controller tests for each path, a PostgreSQL test for the governance assignment, and the Web publish flow
in a browser: hand over, upload a new version as the new maintainer, then assign a Skill left without a maintainer.
