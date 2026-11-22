---
name: add-tracker-adapter
description: Scaffold a new connector for an external system (e.g. Jira, GitHub Issues, Trello, Linear) implementing this project's connector contract (D8). Use when asked to add or integrate support for syncing with a new task tracker or business system.
---

# Add Connector

Use when asked to integrate a new external system into Task Syncronizer. See [AGENTS.md](../../../AGENTS.md) for stack and architecture, and [docs/sync-platform-requirements-v2.0.md](../../../docs/sync-platform-requirements-v2.0.md) for the authoritative contract (D8) and canonical model (D6, D7).

## Steps
1. Create a new module under `connectors/<system-name>/`.
2. Implement the core connector contract (D8): `checkAccess`, `listChanged(scope, since, cursor?)`, `get`, `create`, `update(id, patch)`, `delete`, `listIds(scope)`, attachment methods, `capabilities` (e.g. `supportsPartialUpdate` D108, `supportsIdCursorPagination` D119, `supportsRevisions` D83).
3. Map the system's native fields to the canonical model (`id`, `type`, `updated_at`, `deleted`, `links`, `fields` — D6/D7) only — never call another connector directly (star topology, D6).
4. Keep system-specific API clients and DTOs inside the new connector module — don't leak them into `core/`.
5. Load credentials from environment variables, a secret manager, or a restricted-permission file — never hardcode them, and never let them flow into canonical fields (D90–D91).
6. Register the new connector in the app wiring (`app/`).
7. Add tests: field mapping (unit), contract compliance against a mocked/WireMock-stubbed API client, `update` sending a patch rather than a full overwrite (D99).
8. Update the "Planned architecture" section of [AGENTS.md](../../../AGENTS.md) to list the new connector.

## Notes
- `update` receives a patch (`CanonFieldChange[]`), not a full entity — the connector translates it into the target API's partial-update calls; full overwrite is forbidden (D99).
- Enum, user, and cross-flow-lookup resolution happens in the core, not the connector — the connector receives already-resolved native values (D104) and is a pure structural adapter.
- This skill is a placeholder written before any connector exists. Once the first real connector lands, rewrite these steps to match its actual structure instead of the plan above.
