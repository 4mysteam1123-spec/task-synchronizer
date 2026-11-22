## 1. The `selection` section

- [x] 1.1 `SectionDescriptor` for the `selection` key at `SectionLevel.ENTITY_TYPE`, with a JSON Schema of one opaque subtree per side, shipped in a new `core/.../selection/` package next to the code that reads it (`flow-config`'s registration contract)
- [x] 1.2 Register it with the section registry in `app/`, alongside the sections already contributed
- [x] 1.3 A `SectionCheck` rejecting a subtree keyed by a label the envelope does not declare — **by name**, never ignored. JSON Schema alone cannot express it: the valid keys are whatever that flow's `sides` declares
- [x] 1.4 Test: a document whose selection names side `C` is refused, and the message names `C`
- [x] 1.5 Test: a subtree's contents are preserved verbatim — the core parses nothing inside it (D98)

## 2. Assembling the scope

- [x] 2.1 The one place a declared selection becomes a `ScopeDescriptor`, resolved from `(document, entityType, side)`
- [x] 2.2 A side that declares no selection yields the empty descriptor — "that side in full", which is what every flow does today
- [x] 2.3 Test: the two sides of one entity type each get their own expression, and neither receives the other's
- [x] 2.4 Test: two entity types of one flow each get their own, and neither receives the other's

## 3. `initial-load` stops hardcoding the scope

- [x] 3.1 `InitialLoadBatchHandler` resolves the selection for `(entityType, side)` and passes it to `listChanged`/`listIds`; **delete `WHOLE_SELECTION`** so it cannot be reintroduced
- [x] 3.2 Confirm every enumeration site is covered — the load pass, the counterpart match-index pass, and the resume pass — since each reads a side and each has its own cursor
- [x] 3.3 **Test (fails today): a flow declaring two entity types over one connector loads each record once**, under the entity type whose selection covers it. This is the duplicate-pair defect the change exists to close
- [x] 3.4 Test: an entity type declaring no selection still loads everything — backward compatibility for every flow that exists
- [x] 3.5 Test: a connector that refuses a selection it cannot honour fails the batch loudly, rather than the load falling back to enumerating everything (D98)

- [x] 3.6 **A cursor belongs to the selection it was paged under.** `load_progress` records that selection (V11), and a pass whose declared selection no longer matches re-enumerates that side from the beginning instead of resuming — the counterpart side's key index discarded with it. Raised in review: before this change the scope was a constant, so a persisted cursor was always replayed under the scope that produced it; making it editable is what put the two on the same path (edit, restart, resume)
- [x] 3.7 Test (fails without the guard): a side that drained under one selection, re-declared, loads what the new selection covers rather than reporting itself drained
- [x] 3.8 Test (fails without the guard): a key index built under one counterpart selection is rebuilt, not matched against, once that selection is edited

## 4. `connector-contract` — `entityType` is opaque to a connector

- [x] 4.1 State the rule on the contract's scope requirement, where a connector author meets `scope`'s opacity rule
- [x] 4.2 Add the corresponding checks to `ConnectorContractTestSuite`: a connector handed an entity-type label that names nothing in its system SHALL NOT fail on that ground, and SHALL NOT emit the label as a native type in any request it issues
- [x] 4.3 Confirm the existing connector and every test fixture still pass the suite unmodified

## 5. `flow-config` — what an entity-type key denotes

- [x] 5.1 State that a key under `entityTypes` names a selection, not an external type code; no schema change, no migration
- [x] 5.2 Confirm nothing validates an entity-type key against a connector's discovered types today, so that the statement matches the code rather than merely preceding it

## 6. Documentation

- [x] 6.1 Document the section in [docs/flow-configuration.md](../../../docs/flow-configuration.md) with a worked example, per the registration contract
- [x] 6.2 AGENTS.md: record that an entity type names a selection, that `flow-selection` delivers the scope half of `multi-scope`, and what remains with `multi-scope` (several named scopes, per-scope keying, re-scoping a live flow — the last still blocked on runtime reload)
- [x] 6.3 Record the open documentation obligation: `docs/sync-platform-requirements-v2.0.md` D78 should say a flow's entity type names a selection

- [x] 6.4 Document in [docs/flow-configuration.md](../../../docs/flow-configuration.md) that no save-time check can catch a selection a connector cannot honour, that sferaTasks refuses every non-empty one today, and that editing a selection restarts that side's backfill

## 7. Verify

- [x] 7.1 `./gradlew build` green
- [x] 7.2 Confirm the save path still takes no flow advisory lock — the selection section changes what a document holds, not how it is saved (`SavePathTakesNoFlowLockTest`)
