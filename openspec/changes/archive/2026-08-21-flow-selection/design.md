# Design

## The defect this starts from

`InitialLoadBatchHandler` iterates `flow.entityTypes()` and enumerates with a constant:

```java
private static final ScopeDescriptor WHOLE_SELECTION =
        ScopeDescriptor.of(JsonNodeFactory.instance.objectNode());
...
Page<ExternalEntity> page = connector.listChanged(WHOLE_SELECTION, Instant.EPOCH, cursor);
```

The entity type governs the *bookkeeping* — `load_progress`, the match index, `entity_pair` — and reaches the connector nowhere. Two entity types therefore produce two identical enumerations, and every record is paired twice.

This survived seven archived capabilities because every connector the platform has been tested against holds one flat kind of record: `InMemoryConnector`, `PagedFakeConnector`, `RestStubConnector`, and — until it was measured — the sferaTasks connector, whose module javadoc still says "sferaTasks holds one kind of record, so whatever canonical entity type a flow names, its counterpart over there is a task". The real system holds nine types behind one `/api/v1/entities` collection.

## Decisions

### D-S1: An entity type names a selection, not an external type code

**Decided.** A key under `entityTypes` names a selection this flow addresses. It stays the addressable level `entity_pair`, `load_progress` and `watermark` are keyed by (D78), but it is never sent to an external system as a type code and is opaque to connectors.

A selection is expressed as a query in each side's own language and may match any number of external types. A mapping therefore describes how a *field* resolves to canon and back, not how a *type* does.

*Why not the obvious alternative.* Sending the entity-type key to the system as a type filter is fewer lines and encodes a model that does not hold. The fields an integration maps — title, status, assignee, priority — are the same fields whether the record is a `task` or a `defect`; making the mapping per external type duplicates it across nine types on this system alone, and again for every type added later. It also breaks as soon as two systems disagree about what a type is, which is the normal case: `subtask` on one side may be nothing but a `task` with a parent on the other.

*Why not drop `entity_type` from the platform instead.* It is load-bearing in four archived capabilities: the `entity_pair` per-side uniqueness of F13, the `(flow_id, entity_type, side, scope)` key of `load_progress`, the same key for `watermark`, and `targetEntityType` on `kind: link` fields, where "identity is unique per flow, entity type and side" is what makes a link target resolvable at all. Reinterpreting the key costs nothing and keeps all four intact. Removing it means schema migrations and edits to four archived specs for no behavioural gain — a selection is exactly as addressable as a type.

*Consequence for creation.* Where an external system requires a type on the entities it creates, that value arrives as a mapped field. No connector supplies it from the entity-type key or from a default of its own: a default would file every synchronized record of the flow under one type, succeed, and leave no error anywhere. This is the same prohibition `docs/connector-authoring.md` already states about guessing a native field name.

*Consequence for schema discovery.* `discoverSchema(entityType)` cannot resolve its argument to one type's attribute set when the selection spans types. What a connector reports for such a selection is the connector's business — the union of what the selection can address — and the contract requirement below only forbids it from failing because the label matched no native type.

### D-S2: The selection reaches the connector as the `ScopeDescriptor` the contract already carries

**Decided.** `ScopeDescriptor` is documented as "the flow configuration fragment", and `listChanged(scope, …)`/`listIds(scope, …)` already take it. Nothing new is needed on the D8 surface — the surface has been ready for this since `connector-contract` shipped. What is missing is only that the one caller hardcodes an empty one.

The section attaches at the **entity-type level** with one subtree per side, keyed by the envelope's own side labels (`A`/`B`, D79). Three properties, each for a reason:

- **The core does not interpret a subtree.** A selection is written in the external system's query language; only its connector can parse it. This is `scope`'s existing opacity rule (D98), inherited rather than re-decided.
- **A subtree naming an undeclared side is rejected by name at save time**, the way an unregistered section key is. A selection silently attached to no side is a flow that reads everything while its author believes it reads one project — the failure mode is invisible until the pair count is wrong.
- **A side that declares no selection means that side in full.** This is what every flow does today, so the change is backward-compatible by construction and no existing document needs editing.

*Why a new capability rather than a section on `initial-load`.* `initial-load` is the only reader today, but not the only one that will be: steady-state polling reads both sides too, and `watermark` is keyed the same way. A selection declared inside the backfill's own section would have to be moved the moment `change-detection` needs it, and moving a section key means editing every flow document that used it.

*Why not simply implement `multi-scope`.* `multi-scope` needs several *named* scopes per entity type — which changes the `(flow_id, entity_type, side, scope)` key from carrying a default to carrying real values, and requires the core to invoke `listChanged` once per scope — and it needs re-scoping a live flow, which is blocked on runtime configuration reload (F12, D81) that no change owns yet. One selection per side is the part that is both unblocked and load-bearing.

### D-S3: The contract states that `entityType` is opaque, in the direction nobody wrote down

**Decided.** `connector-contract` already says the core must pass `scope` through without interpreting it. The reverse — that a connector must not interpret the `entityType` the core hands *down* — was never stated, and the first connector against a typed system read it as a native type code.

The failure has no symptom. A stray type written onto a created entity is accepted by the API, and every later comparison sees a value the flow never mapped. So the rule goes in the contract next to `scope`'s, where a connector author will meet it.

A connector *may* use the label to distinguish one selection from another — as a key into its own configuration, or in a message — since it is stable per flow and entity type. What it may not do is send it to its external system, require it to resolve against one, or derive a native default from it.

## What this change deliberately leaves alone

- **`mapping-config`'s section level.** `mappings` and `skipRules` stay at `SectionLevel.ENTITY_TYPE`. Under D-S1 that is now "per selection", which is what the model wants; no schema or code change is needed for the mapping sections at all.
- **The `entity_pair`, `load_progress` and `watermark` keys.** Unchanged, on purpose — see D-S1.
- **Steady-state polling.** `POLL_MERGE_TICK` has no body yet (`change-detection`'s). When it gains one it reads the selection through the same assembly point the backfill uses; nothing here needs revisiting for that.

## Verification

The two tests that matter are the ones that fail today:

- A flow declaring two entity types over one connector loads each record **once**, under the entity type whose selection covers it. Today both entity types enumerate everything and every record is paired twice.
- A record outside a declared selection is never enumerated, and the connector receives the selection its own side declared — not the other side's.

Plus the backward-compatibility test: an entity type declaring no selection still loads everything, so no existing flow changes behaviour.
