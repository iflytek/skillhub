## MODIFIED Requirements

### Requirement: REQ-ADDR-05 Uploads SHALL distinguish creating from updating

New management flows SHALL distinguish creating a Skill from updating a particular existing Skill. When the intended update target is unclear, the Web UI SHALL offer a selection and the CLI SHALL require an explicit selector. The system SHALL NOT pick the first, the most recently updated or any other guessed record. Personal-ownership uniqueness and existing publication-coordinate conflict rules SHALL still apply.

#### Scenario: Maintainer without a personal record
- **WHEN** B has no user-owned Skill with slug `x`, maintains namespace-owned Skill 202 with slug `x`, and uploads `namespace/x` without a selector
- **THEN** the upload is refused with the selection-required error listing 202, and no Skill or version is created

#### Scenario: Explicit update
- **WHEN** B uploads with `skillId` 202
- **THEN** only 202 gets the new version, subject to the existing permission, publication and review checks

#### Scenario: Web update after a handover
- **WHEN** B maintains namespace-owned Skill 202 with slug `x` after a handover and uploads `namespace/x` on the Web publish page
- **THEN** the page offers 202 for selection, and after B selects it only 202 gets the new version

#### Scenario: Token update with an explicit selector
- **WHEN** B runs `skillhub publish --skill-id 202` with a Token that may publish
- **THEN** only 202 gets the new version, subject to the Token's capabilities and the existing checks

#### Scenario: Only updatable candidates are offered
- **WHEN** namespace-owned Skills 202 and 203 share slug `x`, B maintains only 202, and B uploads `namespace/x` without a selector
- **THEN** the selection-required error lists only 202, and after B selects 202 only 202 gets the new version

#### Scenario: Selecting a record the uploader may not update
- **WHEN** B uploads `namespace/x` with `skillId` 203, which B does not maintain
- **THEN** the upload fails exactly as for a `skillId` that does not exist, and no Skill or version changes
