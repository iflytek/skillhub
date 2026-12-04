# OpenSpec conventions

- `openspec/specs/` holds the current, authoritative capability specifications.
- `openspec/changes/` holds active change proposals. A change stays here until its implementation, validation and acceptance are complete.
- Move a finished change with `openspec archive <change>`; archived changes live under `openspec/changes/archive/<date>-<name>/` and keep their proposal, design, tasks and delta specs as history.
- Validate before archiving: `openspec validate <change> --type change`; validate the resulting capability with `openspec validate <capability> --type spec`.
- A completed change must not stay in `openspec/changes/` as an alternative source of truth. If its behavior is superseded, archive it and update the capability spec instead.
- `archive/` is history: do not edit archived proposals to describe current behavior; edit the main spec.
