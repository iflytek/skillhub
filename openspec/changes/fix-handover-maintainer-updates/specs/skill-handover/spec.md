## MODIFIED Requirements

### Requirement: REQ-HO-01 Handover SHALL be started only by an eligible user

| Kind | Skill | Started by | Condition |
| --- | --- | --- | --- |
| Voluntary | Any | Responsible user | Active member |
| Recovery | User-owned | Namespace OWNER | Owner left or is disabled; reason |
| Governance | Namespace-owned | Namespace OWNER or ADMIN | Reason |

The recipient SHALL accept before the change takes effect. When the initiator of a recovery or governance request assigns the Skill to themselves, one explicit confirmation with a reason SHALL replace acceptance.

#### Scenario: Governance reassignment
- **WHEN** a namespace ADMIN reassigns a namespace-owned Skill to member C with a reason
- **THEN** a request is created, and the maintainer changes only when C accepts

#### Scenario: Self-assignment
- **WHEN** a namespace OWNER assigns a namespace-owned Skill to themselves with a reason and confirms
- **THEN** they become maintainer, and the change is recorded as an accepted request

#### Scenario: Governance for a Skill without a maintainer
- **WHEN** a member's removal leaves a namespace-owned Skill with no maintainer, and a namespace ADMIN assigns it to member C with a reason
- **THEN** a request is created, the Skill stays without a maintainer and C gains no rights until C accepts, and C becomes maintainer when C accepts
