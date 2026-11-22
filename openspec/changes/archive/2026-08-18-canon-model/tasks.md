## 1. Canonical model types

- [x] 1.1 Define the canonical entity type: `id`, `type`, `updated_at`, `deleted`, `links`, `fields` (typed bag), plus canon version stamp
- [x] 1.2 Define the `fields` bag as an open, typed-by-config map (no compile-time schema per external system)
- [x] 1.3 Document the field-inclusion criterion in code-level docs so future field additions are checked against it

## 2. Canonicalization and hashing

- [x] 2.1 Add `java-json-canonicalization` (RFC 8785) dependency
- [x] 2.2 Implement `canonicalize(entity) -> bytes` using RFC 8785, explicitly not via default Jackson `ObjectMapper.writeValueAsString`
- [x] 2.3 Implement stable hash function over canonicalized bytes
- [x] 2.4 Unit test: two structurally-equal entities with different construction/property order hash equal

## 3. Reversibility invariant

- [x] 3.1 Add jqwik dependency for generative testing
- [x] 3.2 Define a canonical-value generator (arbitrary valid values per field kind placeholder — coordinate with `mapping-config` capability once its `kind` enum exists)
- [x] 3.3 Implement the generative CI test: `fromCanon(toCanon(x))` hash-equals `x` for generated `x`
- [x] 3.4 Wire this test into CI as a required check, not opt-in

## 4. Snapshot persistence

- [x] 4.1 Design the `entity_pair` snapshot column(s): per-field values, per-field hashes, canon version (coordinate schema with `entity-pair-lifecycle` capability, which owns the rest of `entity_pair`)
- [x] 4.2 Implement snapshot read/write against PostgreSQL (jOOQ)
- [x] 4.3 Implement echo detection: compare freshly polled side hash against snapshot hash for that field

## 5. Rebasing

- [x] 5.1 Implement rebase: recompute snapshot + hashes from current state of both sides, without emitting sync actions for discrepancies found
- [x] 5.2 Implement mandatory dry-run mode that reports what a rebase would change without persisting it
- [x] 5.3 Gate the real rebase run behind a completed dry run (operator confirmation step)

## 6. Vanished-field policy and config validation

- [x] 6.1 Implement skip-with-warning behavior when a mapped field is absent from a discovered schema on read
- [x] 6.2 Config validation against both systems' current discovered schemas at save time — **moved to `mapping-config` §1.4**: the check itself ships here (`connector-contract`'s `MappedFieldValidation` + `SchemaCache`), but its caller is the config save path, which does not exist until `mapping-config` defines the configuration document
- [x] 6.3 The same validation at service startup — **moved to `mapping-config` §1.5**, same reason
- [x] 6.4 Integration test: saving a config referencing a nonexistent field is rejected with a clear error — **moved to `mapping-config` §1.6**, same reason
