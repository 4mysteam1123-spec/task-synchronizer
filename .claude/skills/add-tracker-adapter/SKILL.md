---
name: add-tracker-adapter
description: Scaffold a new connector for an external system (e.g. Jira, GitHub Issues, Trello, Linear) implementing this project's connector contract (D8). Use when asked to add or integrate support for syncing with a new task tracker or business system.
---

# Add Connector

Use when asked to integrate a new external system into Task Syncronizer.

**Read [docs/connector-authoring.md](../../../docs/connector-authoring.md) first** — it is the full guide, written against the implemented contract. This skill is the checklist; that document is the reasoning. See also [AGENTS.md](../../../AGENTS.md) for stack and architecture and [docs/sync-platform-requirements-v2.0.md](../../../docs/sync-platform-requirements-v2.0.md) §7.3 for the authoritative requirements.

## Steps
1. Create a new module under `connectors/<system-name>/`, add it to `settings.gradle`, and depend on `project(':core')` plus `testFixtures(project(':core'))`.
2. Implement `org.tasksyncronizer.core.connector.Connector` (D8): `checkAccess`, `listChanged(scope, since, cursor?)`, `get`, `create`, `update(id, patch)`, `delete`, `listIds(scope)`, attachment methods, `capabilities` (`supportsPartialUpdate` D108, `supportsIdCursorPagination` D119, `supportsRevisions` D83).
3. Return the system's **native** JSON from `get`/`listChanged` (`ExternalEntity`). Do not canonize in the connector — the core's JSONata mapping layer does that (D100). Never call another connector directly (star topology, D6).
4. Pick a write path: extend `PartialUpdateApplier` if the API supports partial writes, or `ReadModifyWriteUpdater` if it only accepts whole-resource writes — and declare the matching `PartialUpdateSupport` (D108).
5. Wrap the HTTP client in `ExternalApiGuard` (D19), and classify failures as `TransientConnectorException` vs `ConnectorException` honestly — the retry tiers key on it (D35).
6. Keep system-specific API clients and DTOs inside the new connector module — don't leak them into `core/`.
7. Load credentials from environment variables, a secret manager (Vault recommended, not required), or a restricted-permission file — never hardcode them, and never let them flow into canonical fields (D90–D91).
8. Register the new connector in the app wiring (`app/`).
9. Add tests: extend `ConnectorContractTestSuite` for contract compliance, plus your own tests for the API's semantics, pagination and error mapping.
10. Update the architecture section of [AGENTS.md](../../../AGENTS.md), and include `ConnectorLimitations.describe(...)` output in the module README where it is non-empty (D108/§12).

## Notes
- `update` receives a patch (`CanonFieldChange[]`), not a full entity — full overwrite is forbidden (D99), and the contract suite checks it at the wire.
- Many-cardinality link fields arrive as `{added, removed}`, not a merged array (D117); `create` gets the full list instead.
- Enum, user, and cross-flow-lookup resolution happens in the core — the connector receives already-resolved native values (D104) and is a pure structural adapter.
- REST only; no JDBC into the external product (N2), enforced by `:connectors:<name>:check`.
- No connector module exists yet. `core/src/test/.../RestStubConnector.java` is the worked example; once the first real connector lands, revisit these steps against its actual structure.
