## Why

Every integration the platform will ever have — Jira, another tracker, a CRM — enters the system through the same narrow seam: a connector. `canon-model` fixes what a connector produces (the canonical entity); this capability fixes how a connector is called, what it must guarantee about pagination and rate limits, and — critically — where the boundary between "core" and "connector" runs for two things the core must never touch: full-entity overwrites and integration secrets. Without this contract nailed down before code, each new connector would re-derive its own answer to "what does `update` receive," "who owns retries," and "where do credentials live," and F2's promise ("new integration flow added via connector + config, no core changes") would quietly erode with every connector that guesses differently.

## What Changes

- Define the connector interface surface: `discoverSchema`, `listChanged(scope, since)`, `get`, `create`, `update(id, patch)`, `delete`, `listIds(scope)`, attachment operations, and a `capabilities` descriptor (D8).
- Require runtime schema discovery with caching and change detection, so newly added external fields become usable without a connector redeploy (D9).
- Require connector-side rate-limit handling: throttling, backoff with jitter, and a circuit breaker around the external API (D19).
- Require two-level retry handling: in-process retries (transient failures within a single attempt) and scheduler-level retries that survive a service restart (D35).
- Fix that credential acquisition, storage, and rotation are entirely the connector's responsibility — the core never receives, stores, or transports a secret (D90, N10).
- Forbid secrets from leaking into any core-owned artifact: flow configuration, canonical entities, snapshots, `operation_log`, `sync_incident` (D91).
- Fix `scope` as an explicit, opaque JSON parameter on `listChanged`/`listIds` that the core passes through without interpreting (D98).
- Require `update` to receive a patch — a diff against the last snapshot (RFC 6902 / zjsonpatch) — never a full entity; forbid full-entity overwrite on write; `create` still receives the whole entity because no snapshot exists yet (D99).
- Fix that every value inside a `CanonFieldChange` passed to `update` is already fully resolved by the core (enum, user, lookup) — the connector is a pure structural adapter with no resolution logic of its own (D104).
- Define the `supportsPartialUpdate` capability flag: `true` means the connector never needs to read before writing; `false` means the connector must perform its own read-modify-write, guard it with the external system's optimistic-concurrency mechanism where one exists, and report a detected write-time version conflict as a `CONCURRENT_MODIFICATION` incident (D108).
- Define the structural `{added[], removed[]}` patch shape for `link` fields with `cardinality: many`, replacing the single-resolved-value shape used elsewhere, because most external systems expose only add/remove operations for links, not bulk replace (D117).

No BREAKING changes — this is a new capability with no prior contract to break.

## Capabilities

### New Capabilities
- `connector-contract`: the narrow, uniform contract every connector implements to bridge an external system to the canonical model — discovery, paginated change listing, capabilities-flagged patch-based writes, and credential handling that never touches the core.

## Impact

- Depends on `canon-model`: connectors map native representations to the canonical model defined there (`id`, `type`, `updated_at`, `deleted`, `links`, `fields`); `CanonFieldChange` values in a patch are expressed in canon terms.
- Consumed by `mapping-config` (patch construction relies on the `kind`-based resolution this contract assumes is already done) and by every future per-system connector (F2: "new integration flow added via connector + config, no core changes").
- Source: `docs/sync-platform-requirements-v2.0.md` §7.3 (D8, D9, D19, D35, D90, D91, D98, D99, D104, D108, D117), §3 (F2), §4 (N2, N10).
- No code exists yet; this proposal fixes the contract "before writing any code," per the requirements doc's own first-steps guidance (§13).
