## Why

The platform cannot tell a connector *which records a pass is about*. `InitialLoadBatchHandler` loops over `flow.entityTypes()` and calls `listChanged(WHOLE_SELECTION, …)` — a hardcoded empty scope — once per entity type. Nothing distinguishes the passes.

Against an external system holding one flat kind of record that is coherent, and every fake and stub the platform has ever been tested with is exactly that. Against a system with typed entities it is a defect with two heads:

- **Every record is loaded once per declared entity type.** A flow declaring `task` and `defect` enumerates the same full listing twice and creates two `entity_pair` rows for each record, one under each entity type. Nothing raises, because from the load's point of view both passes did their job.
- **A flow cannot narrow what it synchronizes at all.** `ScopeDescriptor` exists on the D8 surface for exactly this and is documented as "the flow configuration fragment", but no flow can author one: the only value ever constructed is empty, and the one real connector rejects every non-empty scope because there was no way for one to be declared.

The first real external system this platform points at — sferaTasks — holds **9 entity types** (`task`, `defect`, `subtask`, `epic`, `story`, `feature`, `approvals`, `bug`, `rds`) against a single `/api/v1/entities` collection. So the defect is not hypothetical and it is not sferaTasks-specific: it is what happens whenever an external system is richer than the fixtures.

Fixing it needs a decision about what an entity type *is*, because the obvious fix — send the entity-type key to the external system as a type filter — encodes the wrong model. A mapping would then have to be written per external type, duplicated across `task`, `defect`, `epic` and every type added later, even though the fields being mapped are the same fields.

## What Changes

**A flow's selection is a query in each side's own language, and a mapping describes how one field resolves to canon and back — not how one external type does.**

- A **key under `entityTypes` names a selection**, not a code an external system recognizes. It remains the addressable level `entity_pair`, `load_progress` and `watermark` are keyed by (D78) — no re-keying, no migration — but the core never sends it to an external system, and never requires it to resolve against one. A selection may span any number of external types; where a system requires a type on creation, that value arrives as an ordinary mapped field.
- A new capability **`flow-selection`** owns the per-side selection expression: a section registered at the entity-type level carrying one opaque subtree per side, validated against the sides the envelope declares, and assembled into the `ScopeDescriptor` the D8 surface already takes. The core does not interpret a subtree — a selection is written in the external system's language and only its connector can read it.
- **`InitialLoadBatchHandler` stops hardcoding `WHOLE_SELECTION`** and passes the selection the flow declared for that `(entityType, side)`. The constant is deleted so it cannot be reintroduced.
- **`connector-contract` states that the `entityType` a connector receives is opaque to it** — on `discoverSchema` and as `EntityDraft.type`. The contract already says the core must not interpret `scope`; this is the same rule in the other direction, and it was never written down. A connector may use the label to distinguish one selection from another, but must not send it onward as a native type or derive a native default from it.

A side that declares no selection means that side in full, so every flow that exists today behaves exactly as it does now.

### Scope

This is the **first half of `multi-scope`**, delivered separately because it is what unblocks a connector against any real multi-type system — the same way `initial-load` delivered the link half of `links-attachments` ahead of the rest.

What stays with `multi-scope`: several *named* scopes per selection (the core invoking `listChanged` once per scope), per-scope progress keying beyond the default value already in the key, and re-scoping a live flow — which needs the runtime configuration reload (F12, D81) that `multi-scope` is already blocked on.

Explicitly **not** here:

- Any connector work. `sfera-tasks-real-api` depends on this change and carries all of it.
- A schema migration. `entityTypes` keeps its keying; only what the key *denotes* is stated.
- An operator-facing surface for authoring a selection (N8) — `operator-console`'s, like every other authoring surface.

## Capabilities

### New Capabilities
- `flow-selection`: which records of each side a flow's selection covers — the entity-type-level section carrying one opaque per-side expression, its validation against the flow's declared sides, and its delivery to a connector as the `ScopeDescriptor` of the D8 surface (F16, D78, D98).

### Modified Capabilities
- `initial-load`: the scope handed to a connector comes from the flow's configuration instead of a hardcoded empty descriptor; an entity type is a named selection rather than an external type code.
- `flow-config`: states what a key under `entityTypes` denotes — a selection this flow addresses, never a type code an external system recognizes.
- `connector-contract`: states that the `entityType` a connector receives is the flow's own label and opaque to it, so a connector never sends it to its external system as a native type.

## Impact

- **`core/`**: a new `selection` package — the `SectionDescriptor`, its validation, and the one place a declared selection becomes a `ScopeDescriptor`. `InitialLoadBatchHandler` takes the selection instead of the constant. No Flyway migration.
- **`app/`**: the selection section is registered with the section registry alongside the others; the end-to-end test's flow document gains a selection.
- **`docs/flow-configuration.md`**: the new section documented with a worked example, per `flow-config`'s registration contract.
- **Depends on**: `flow-config`, `initial-load`, `connector-contract` — all archived and implemented. Nothing here is blocked.
- **Blocks**: `sfera-tasks-real-api`, which cannot filter or avoid duplicate loading without it.
- **Unblocks**: the remainder of `multi-scope`, which now builds on a declared selection rather than defining one.
- **Open documentation obligation**: `docs/sync-platform-requirements-v2.0.md` D78 states the entity type as though it named an external type. It should say a flow's entity type names a selection. This change does not edit the requirements doc.
