## ADDED Requirements

### Requirement: Dedicated authorized directory source

The system SHALL configure a read-only Feishu directory source within one Organization. It SHALL verify access to the selected ordinary directory group and its direct user members before using their data for reconciliation.

#### Scenario: App token works but the selected group is inaccessible

- **WHEN** the Feishu application obtains an access token but lacks permission to read the selected group or its members
- **THEN** the connection test reports insufficient access and leaves the existing directory facts unchanged.

#### Scenario: The administrator enters an inaccessible group during setup

- **WHEN** the administrator attempts to save a source whose group or direct users cannot be read completely
- **THEN** the source is not saved and the administrator can correct the group ID and retry.

### Requirement: Complete read before preview

The system SHALL fetch all pages and required member records for the selected scope before producing an applicable preview. Partial or ambiguous reads SHALL preserve the previous data and explain the failure.

#### Scenario: Later page fails

- **WHEN** Feishu returns a successful first page and a later page fails or has a missing or repeated continuation token
- **THEN** the run reports a read failure and no applicable preview or membership removal is produced.

#### Scenario: Feishu returns success at the HTTP layer with a business error

- **WHEN** a response contains a nonzero Feishu business code
- **THEN** the run treats the page as failed and exposes a safe diagnostic to the administrator.

### Requirement: Stable identity and source ownership

The system SHALL use connection-scoped external group and user IDs. The system SHALL manage directory facts within the selected scope and preserve platform accounts, hand-managed memberships, other directory sources and SkillHub permissions.

#### Scenario: A user has left the selected group

- **WHEN** the administrator confirms a current preview for which verified upstream group membership no longer includes the user
- **THEN** only the direct membership edge owned by the source is removed and the user and other memberships remain intact.

#### Scenario: A group is no longer visible after an authorization change

- **WHEN** the selected group or the app-granted scope changes and completeness cannot be verified
- **THEN** the run reports a scope change and the data remains available for a new authorized read.

### Requirement: Preview, confirmed application and history

The system SHALL distinguish previews from applied runs, reject stale or concurrent changes to a preview and record the result of an application. An identity administrator SHALL be able to execute and inspect the complete workflow in the organization page.

#### Scenario: Administrator performs an end-to-end reconciliation

- **WHEN** the administrator tests a working source, starts a read, reviews and confirms a current preview
- **THEN** the selected updates are applied once and the page shows the outcome and can display it after refresh.

#### Scenario: Source is paused or a preview is no longer current

- **WHEN** an administrator tries to apply a preview after the connection was paused, reconfigured or relevant local data changed
- **THEN** the operation is rejected without partial writes and the page explains how to obtain a fresh preview.

#### Scenario: Same data is synchronized again

- **WHEN** the same scope and upstream data are read after the previous preview was applied
- **THEN** the new preview shows no effective changes and the existing local resource IDs and member edges remain unchanged.

### Requirement: Connection-scoped directory source management and run history

Identity Access SHALL show authorized connection categories together in separate sections. Feishu SHALL offer manual reconciliation and run history from its source. Existing links SHALL reach the matching section or history with the same permission checks.

#### Scenario: A current Feishu preview requires confirmation

- **WHEN** an identity administrator opens directory sources within Identity Access and the active Feishu source has a current preview with effective changes
- **THEN** the page offers one primary review entry for this source, groups changes by action, and explains the effect of removing a source-owned relationship before confirmation.

#### Scenario: A completed preview is visible in history

- **WHEN** the administrator applies a preview and opens run history for the Feishu source
- **THEN** the applied outcome is visible and the same preview is no longer available to confirm.

#### Scenario: A viewer has read-only directory access

- **WHEN** a viewer without directory management permission visits sources or history
- **THEN** the console displays authorized data and does not offer setup, lifecycle, preview, or apply actions.
