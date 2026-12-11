# Tasks

## Before implementation

- [ ] Maintainers confirm the design and answer its two questions.

## Web publish

- [ ] Return candidate Skill IDs with the selection-required error.
- [ ] Publish page: offer a selection on that error and resubmit with `skillId`.
- [ ] Updates started from a Skill pass its `skillId`.
- [ ] Regenerate OpenAPI types and check consumers.

## Token publish

- [ ] Accept `skillId` on Token publishes through the candidate path, with the usual checks.
- [ ] Tests: maintainer's Token updates the selected record; a Token without rights is denied as if the ID did not exist.

## Governance without a maintainer

- [ ] Allow GOVERNANCE start when the Skill has no responsible user.
- [ ] Tests: unit, controller and PostgreSQL for assignment after member removal.

## Acceptance

- [ ] Browser: hand over, update as the new maintainer, assign a Skill left without a maintainer.
- [ ] `openspec validate fix-handover-maintainer-updates --strict`.
