# Design

## 1. Web publish selects the record

- The selection-required error keeps its message and status (409) and also returns the candidates as data:
  `errorCode: error.skill.selectionRequired` and `data.candidates[]` with `skillId`, `displayName` and `visibility`.
  The server builds the list, and it contains only records the caller may update (REQ-ADDR-08). The Web never
  derives candidates itself.
- On that error, the publish page lists the candidates and resubmits with the chosen `skillId`. It never picks one
  itself (REQ-ADDR-05). A precheck confirmation after the selection keeps the same `skillId`.
- The server checks the selected record again on resubmit: it must match the namespace and slug, and the caller must
  still be allowed to update it.
- An update started from a Skill (My Skills) passes that Skill's `skillId` from the start, and the page reads that
  record's detail and published version by ID (REQ-ADDR-07).

### Name conflicts with other same-slug records

Without a change here, FenjuFu's case (two published same-slug records, only one of which the caller can update)
fails with `nameConflict` both with and without a selection, because every other published record blocks the upload.
The rule is narrowed only where no new publication coordinate is claimed:

- A slug-only upload by a user without a personal record, who maintains at least one published candidate, gets the
  selection-required error listing only those candidates instead of a conflict with a record they cannot update.
  Without such a candidate the conflict stands as before.
- An upload with `skillId` into a record that already has a published version, at its current visibility, is not
  blocked by other same-slug records. Any other upload with `skillId`, including one that changes visibility, keeps
  the existing conflict check (REQ-ADDR-01).

This is a policy point for maintainers to confirm.

Known limit: avatar actions on the publish page still address the Skill by slug; they are outside this change.

## 2. Token publishes accept `skillId`

- `CliSkillAppService.publish` drops the blanket refusal. It was added with `--skill-id` itself, so the flag never
  worked for Token publishes; it reads as a shortcut rather than a policy.
- A Token publish with `skillId` goes through the existing candidate path with the selected record. The Token must
  still pass the publish route's scope and the Token capabilities that path already applies (`skill:submit`,
  `skill:manage` for visibility changes), and the user must be allowed to update the selected record. Both apply;
  neither replaces the other.
- The Web publish route had the same gap the other way round: a Token request silently ignored `skillId`. It now
  passes it on too.
- The CLI already sends `--skill-id`; no CLI change.

## 3. A wrong `skillId` reveals nothing

- An upload whose `skillId` the caller may not update fails exactly like one whose `skillId` does not exist under
  that namespace and slug (`error.skill.notFound`), so an ID does not confirm that a record exists (REQ-ADDR-02).

## 4. Governance without a maintainer

- `SkillHandoverService.start` requires a responsible user for VOLUNTARY and RECOVERY only. For GOVERNANCE on a
  namespace-owned Skill, "no maintainer" is valid and the recipient check against the responsible user is skipped.
- Completion already handles a missing previous responsible user. Nothing changes until the recipient accepts.

## Verification

- Domain tests: candidates listed only for records the caller maintains; with two same-slug records of which the
  caller can update one, only that one is listed and only that one gets a version; a foreign `skillId` fails like a
  missing one; a Token publish with `skillId` updates that record and still needs `skill:submit`.
- App tests: the error carries the candidates; Web and Token publish pass `skillId` on.
- PostgreSQL: member removal leaves a Skill without a maintainer; a governance assignment creates a pending request;
  the Skill and the recipient's rights stay unchanged until the recipient accepts; acceptance makes them maintainer.
- Web unit tests for the selection, and the flow in a browser: hand over, upload a new version as the new
  maintainer, then assign a Skill left without a maintainer.
