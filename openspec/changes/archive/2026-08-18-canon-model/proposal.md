## Why

The sync engine (any connector, the mapping-config interpreter, conflict resolution, rebasing) needs one stable, minimal model to reason about an entity, independent of what any given external system happens to call its fields. Without a explicit contract for that model — which fields exist, how they're identified, how they're hashed for comparison — every capability built on top of it (connector-contract, conflict-resolution, entity-pair-lifecycle, and beyond) would each have to invent its own answer, and those answers would drift.

## What Changes

- Introduce the canonical entity model as the sync engine's only vocabulary: `id`, `type`, `updated_at`, `deleted`, `links`, `fields` — nothing else is interpreted by the core.
- Fix enumerations (statuses, priorities, link types) as never canonized — their translation tables live in per-flow configuration, not in the model's type system.
- Fix the field-inclusion criterion: a field enters the canonical model only if the engine makes a decision based on it.
- Require RFC 8785 (JSON Canonicalization Scheme) as the only serialization allowed before hashing a canonical entity — plain Jackson serialization is forbidden because unstable key ordering produces false-conflict storms.
- Require a persisted per-pair snapshot of the last mutually agreed state, used both as the three-way-comparison baseline and as the mechanism for detecting a side's echo of its own write.
- Require the reversibility invariant (`fromCanon(toCanon(x))` preserves hash) as a CI-enforced, generatively-tested contract.
- Define rebasing: recomputing snapshots from current state without treating discrepancies as changes, gated by a mandatory dry run.
- Define the vanished-field policy (skip + warn, not fail) — the runtime half of the schema-drift answer. Its configuration-time half (validating a mapping against both systems' live schemas at save time and startup, D11) is stated as a requirement of `mapping-config`, which owns the configuration document and its save path; the field-existence check it calls is `connector-contract`'s `MappedFieldValidation`.

## Capabilities

### New Capabilities
- `canon-model`: the canonical entity model, its versioning, its hashing/reversibility contract, and rebasing — the shared vocabulary every connector, mapping rule, and merge decision in the platform is built on.

## Impact

- Affects every other capability in this platform: `connector-contract` maps to this model; `mapping-config` interprets fields typed against it; `conflict-resolution` and `entity-pair-lifecycle` compare and persist state expressed in it. This capability has no dependencies of its own — it is the foundation others build on.
- Source: `docs/sync-platform-requirements-v2.0.md` §6.2, §6.3, §7.2 (D6, D7, D10, D44–D50). D11 (config validation against live schemas) is sourced from the same sections but owned by `mapping-config`.
- No code exists yet; this proposal establishes the contract "before writing any code," per the requirements doc's own first-steps guidance (§13).
