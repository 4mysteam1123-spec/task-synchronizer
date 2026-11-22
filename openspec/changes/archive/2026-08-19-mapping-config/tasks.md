## 1. Mapping section schema

This capability owns two sections of the flow configuration document — `mappings` and `skipRules` — not the document itself. The envelope (sides, entity types), the section registry, the save path and startup validation belong to `flow-config`.

- [x] 1.0 Extend `flow-config`'s registry with an optional `SectionCheck` a section owner registers next to its schema, run by `SectionValidator` immediately after that subtree satisfies the schema, reporting `ConfigViolation`s attributed to the section — the rules this capability needs (D44 reversibility, a reference to a table the side declares, a `kind`'s structural constraints) are not expressible in JSON Schema, and the alternative is a second validation entry point task 1.4 forbids. Delta in `specs/flow-config/spec.md`; not run over a subtree the schema already rejected
- [x] 1.1 Define the JSON schema for a mapped field: `canonField`, `kind`, `read`, `write`, `direction`, plus kind-specific attributes (the *name* of the translation table plus `onUnmapped` for `enum` — the table itself is declared on the side, task 1.2, not inline here; `onUnmapped` for `user`; `cardinality`/`mergeStrategy` for `link`; `sourceFlow`/`sourceEntityType`/`sourcePath`/`joinBy`/`recalcInterval`/`onSourceMissing` for `crossFlowLookup`) (D100). This is the schema of the `mappings` section, per side, at `flow-config`'s entity-type level — do not define the enclosing document here
- [x] 1.2 Define the JSON schema for a side's named translation tables (`enumMap`), referenced by name from `kind: enum` fields rather than declared inline on a field (D45), including validation that a table is reversible — distinct native values map to distinct canonical values, since the same table is traversed backwards on write (D44)
- [x] 1.3 Define the JSON schema for a skip-record condition: `condition` (JSONata boolean expression) plus optional `appliesTo` (D106) — the `skipRules` section, same level
- [x] 1.4a Compile every declared expression (`read`, `write`, `joinBy`, a skip rule's `condition`) and parse every `recalcInterval` in the registered `SectionCheck`s, so a fault whose only other reader is a sync cycle is reported to the analyst who can still fix it — JSON Schema can say a string is non-empty and starts with `P`, not that it compiles or that `java.time` accepts it
- [x] 1.4 Register both section descriptors with `flow-config`'s section registry (networknt/json-schema-validator, already on `core`'s compile path) so that an unrecognized `kind` or a malformed field shape is rejected by the one save path — do not add a second validation entry point
- [x] 1.5 Derive the `MappedNativeField`s of the registered sections and contribute them to the discovered-schema check `flow-config`'s save path runs (D11): the check itself is `connector-contract`'s `MappedFieldValidation` over the cached `ConnectorSchema`, the save path is `flow-config`'s, and this capability supplies only what is checked
- [x] 1.6 Add no startup hook here and claim no startup coverage of the mapped-field half: `flow-config`'s startup pass reuses the same contribution, but the discovered-schema cache is cold at startup, so the check is skipped there by construction (D11). Test that a cold cache produces no violation for an otherwise valid configuration — a schema that has not been discovered yet must never be reported as a missing field
- [x] 1.7 Integration test: saving a config whose `mappings` section references a nonexistent field is rejected with a clear error naming the offending field (was `canon-model` §6.2–6.4; the save path it exercises is `flow-config`'s, the mapped-field contribution it asserts on is this capability's)

## 2. Built-in JSONata resolve functions

- [x] 2.1 Implement `$mapEnum(nativeValue, tableName, reverse?)` resolving `tableName` against the named tables declared on the side being evaluated (D100, D45)
- [x] 2.2 Implement `$resolveUser(value, matchType, reverse?)` against a `UserIdentityResolver` interface defined here — both directions, because a user field's `write` starts from the canonical identity and needs the native identifier back, exactly as `$mapEnum`'s reverse does (D105) — plus the empty-registry implementation of it: with nothing recorded, every identifier is unmapped and the field's `onUnmapped` policy fires (D26) — a specified behavior, not a placeholder. The matching/normalization algorithm (F10) is `user-mapping`'s and replaces this implementation without changing the function or any flow's expressions (D100)
- [x] 2.3 Implement `$lookup(...)` against a `CrossFlowValueSource` interface defined here, plus the no-subscription implementation of it: with nothing registered, the source is not ready and `onSourceMissing: defer` fires (D93) — a specified behavior, not a placeholder. The subscription and recalculation tick (D101, D102) are `cross-flow-dependencies`' and replace this implementation without changing the function. Note a `kind: crossFlowLookup` field has no `read` expression of its own (task 3.7), so `$lookup()` is what other fields' and skip rules' expressions call
- [x] 2.4 Register all three functions once in the core JSONata execution context, shared across all flows
- [x] 2.5 Unit test: with the empty-registry `UserIdentityResolver` and the no-subscription `CrossFlowValueSource` in place, a `kind: user` field raises its `onUnmapped` policy and a `crossFlowLookup` field defers — neither throws, and neither silently yields null
- [x] 2.6 Unit test: two flows invoking `$mapEnum()` with same-named but differently-populated tables resolve independently and correctly

## 3. Field-kind evaluation

- [x] 3.1 Implement `kind: scalar` direct expression evaluation
- [x] 3.2 Implement `kind: enum` evaluation via `$mapEnum()`, resolving the table by name against the side's declared tables, including `onUnmapped` policy dispatch (`incident` / `defaultValue`-style policies); reject a reference to a table the side does not declare
- [x] 3.3 Implement `kind: user` evaluation via `$resolveUser()`, including unmapped-user policy dispatch
- [x] 3.4 Implement `kind: link, cardinality: one` evaluation (single resolved link value)
- [x] 3.5 Implement `kind: link, cardinality: many` evaluation (collection of resolved link values; hand off merge-strategy application to the conflict-resolution capability)
- [x] 3.6 Implement `kind: attachmentRef` evaluation (metadata-only mapping; binary transfer via the separate attachment channel)
- [x] 3.7 Implement `kind: crossFlowLookup` evaluation entry point: the canonical value comes from the source flow's snapshot, so no `read` expression against either of this flow's own sides is accepted; a `write` expression for this flow's target side IS accepted, because the recomputed value is materialized there (D94, D103) — this field is not `direction: readOnly`
- [x] 3.8 Unit tests per kind, using the worked values from `docs/sync-platform-mapping-examples.md` §1–§7 as fixtures

## 4. Directional mapping (read/write split, readOnly)

- [x] 4.1 Implement separate `read`/`write` expression evaluation per field
- [x] 4.2 Implement `direction: readOnly` exclusion from all write paths (`update` patch construction)
- [x] 4.3 Implement `direction: readOnly` exclusion from `create` payload construction (D118), and separately exclude `kind: crossFlowLookup` from `create` for a different reason — no recalculated value exists before the pair does. Do not implement these as one rule: a `readOnly` field is never written at all, a lookup field is written from the first `update` onward
- [x] 4.4 Config validation: reject a `crossFlowLookup` field that declares a `read` expression against either of its own flow's sides, and reject any configuration of it that would write back to the source flow (D94)
- [x] 4.5 Unit test: `create` payload for a flow with a mapped `readOnly` field omits that field entirely
- [x] 4.6 Unit test over the field-inclusion function alone: given a pair that already exists and a `CrossFlowValueSource` that now returns a value, the writable-field set includes the `kind: crossFlowLookup` field and still excludes the `direction: readOnly` one. The end-to-end assertion — that this set becomes the first `update` after creation — needs the recalculation tick (`cross-flow-dependencies`) and the write path (`entity-pair-lifecycle`), and belongs to whichever of those lands last

## 5. Directional skip rules

- [x] 5.1 Implement skip-condition evaluation with `appliesTo` dispatch (`bothDirections` / `toOwn` / `toExternal`)
- [x] 5.2 Expose the result as a decision function — given a record and the direction of an operation, is that operation suppressed, plus the incidents of any rule that could not be evaluated at all — rather than reaching into a write path. Consulting it at the moment an entity would be created or written is `entity-pair-lifecycle` §2.5, where that moment is defined; do not add a second call site here
- [x] 5.3 Unit test of the decision function (from examples doc §9.7): a draft record with `appliesTo: toExternal` yields *suppressed* for an outbound create and *not suppressed* for an inbound update on an existing pair — the asymmetry is observable in the decision alone, without a write path
- [x] 5.4 Unit test: omitted `appliesTo` defaults to `bothDirections`
- [x] 5.5 Unit test: a rule whose condition cannot be evaluated does not suppress the record; a source flow that is still loading (D93) raises nothing, while an unmapped value, an unmapped user or a data-dependent evaluation failure comes back as an incident on the decision rather than as an exception out of the cycle

## 6. Dynamic/custom field support

- [x] 6.1 Confirm by construction that a mapped field addresses a native field by name only, with no enumeration of permitted names anywhere in the section schema — so a field first seen by `discoverSchema` is mappable the moment it is discovered, with no schema or code change (F5, D9)
- [x] 6.2 Integration test: a custom field discovered at runtime is mappable with any `kind` using the same configuration mechanism as a built-in field

## 7. Analyst documentation

- [x] 7.1 Document the full `kind` vocabulary, directional options, and skip-rule semantics for analysts, cross-referencing `docs/sync-platform-mapping-examples.md`
