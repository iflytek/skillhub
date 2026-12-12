# Tasks

## Web publish

- [ ] Return the caller's updatable candidates as data with the selection-required error.
- [ ] Publish page: offer a selection on that error and resubmit with `skillId`, also after a precheck confirmation.
- [ ] Updates started from My Skills pass the Skill's `skillId`, and the page reads that record by ID.
- [ ] Web publish with a Token passes `skillId` on instead of ignoring it.
- [ ] Other same-slug records do not block a selection, or an update of an already published record at its current visibility.

## Token publish

- [ ] Accept `skillId` on Token publishes through the candidate path; Token capabilities and the user's update right both apply.
- [ ] A `skillId` the caller may not update fails like one that does not exist.

## Governance without a maintainer

- [ ] Allow GOVERNANCE start when the Skill has no responsible user.
- [ ] PostgreSQL test from member removal to acceptance; nothing changes before acceptance.

## Acceptance

- [ ] Backend, Web and CLI checks for the touched areas.
- [ ] Browser: hand over, update as the new maintainer, assign a Skill left without a maintainer.
- [ ] `openspec validate fix-handover-maintainer-updates --strict`.
