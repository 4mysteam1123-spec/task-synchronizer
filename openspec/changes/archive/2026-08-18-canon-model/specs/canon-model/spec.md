## Purpose

Defines the canonical entity model the sync engine reasons about — a minimal, connector-agnostic representation (`id`, `type`, `updated_at`, `deleted`, `links`, `fields`) plus the versioning, hashing, and reversibility contract that make three-way comparison, echo detection, and rebasing possible across arbitrary connectors.

## ADDED Requirements

### Requirement: Canonical model scope
The canonical model SHALL represent only the properties the sync engine makes decisions on: `id`, `type`, `updated_at`, `deleted`, `links`, `fields` (D6, D7). All other data SHALL be treated as opaque and SHALL NOT be interpreted by the core.

#### Scenario: Connector maps only to canon, never to another connector
- **WHEN** a connector for an external system is implemented
- **THEN** it SHALL map the system's native representation only to canonical model fields, and SHALL NOT read from or write to another connector's native representation directly

### Requirement: Enumerations are not canonized
Enumerated values (statuses, priorities, link types, and similar closed value sets) SHALL NOT be part of the canonical model's type system (D45). Their translation tables SHALL live in per-flow configuration.

#### Scenario: External system introduces a new status value
- **WHEN** an external system adds a status value not yet present in the flow's enum mapping table
- **THEN** representing it SHALL require only a configuration update, not a change to the canonical model

### Requirement: Field-inclusion criterion
A field SHALL be added to the canonical model only if the sync engine makes a decision based on it — conflict detection, merge, or routing (D49). Fields the engine does not act on SHALL NOT be added to the canon merely because a connector happens to expose them.

#### Scenario: Field proposed for canon addition
- **WHEN** a new canonical field is proposed
- **THEN** the proposal SHALL identify which engine decision (conflict detection, merge, or routing) depends on that field, or SHALL be rejected

### Requirement: Unmapped native fields are preserved
Fields present in a connector's native representation but not mapped to any canonical field SHALL be left unchanged by the sync engine (D46).

#### Scenario: Update patch applied to an entity with unmapped native fields
- **WHEN** the sync engine applies an update patch to an external entity
- **THEN** native fields absent from the flow's mapping configuration SHALL remain exactly as they were before the patch

### Requirement: Canon version is stamped on every snapshot
Every persisted entity-pair snapshot SHALL record the canonical model version under which it was produced (D47).

#### Scenario: Snapshot read for comparison
- **WHEN** the sync engine reads a persisted snapshot for three-way comparison
- **THEN** the snapshot SHALL carry a canon version identifier alongside its field values and hashes

### Requirement: Reversibility invariant
For every canonical field mapping, `fromCanon(toCanon(x))` SHALL yield a value with the same stable hash as `x` (D44). This invariant SHALL be verified by a generative test in CI, covering every field `kind`.

#### Scenario: Mapping change breaks round-trip conversion
- **WHEN** a mapping configuration or connector change causes `fromCanon(toCanon(x))` to no longer hash-equal `x` for some generated `x`
- **THEN** the CI generative reversibility test SHALL fail before the change can reach production

### Requirement: Stable hashing via RFC 8785
Canonical entity serialization performed before hashing SHALL use RFC 8785, the JSON Canonicalization Scheme (§6.3). Default JSON-library serialization (e.g. unconfigured Jackson output) SHALL NOT be used for hashing.

#### Scenario: Same logical entity, different key order
- **WHEN** two in-memory representations of the same canonical entity differ only in JSON property order
- **THEN** their RFC 8785-based hashes SHALL be identical

### Requirement: Persisted snapshot as comparison baseline
The sync engine SHALL persist, per entity pair, a snapshot of the last mutually agreed canonical state (§6.3). This snapshot SHALL serve both as the baseline for three-way comparison and as the sole mechanism for detecting a side's echo of its own prior write.

#### Scenario: Poll returns a side's own prior write unchanged
- **WHEN** a poll returns data for a side whose canonical hash equals the persisted snapshot hash for that field
- **THEN** the sync engine SHALL treat it as an echo, not as a new change requiring action

### Requirement: Rebasing recomputes snapshots without treating divergence as change
A rebase operation SHALL recompute entity-pair snapshots and hashes from the current state of both sides without interpreting any discrepancy discovered during that recomputation as a change to be synchronized (D48). Rebasing SHALL require a dry run before being applied to production data.

#### Scenario: Canon version migration requires realignment
- **WHEN** the canonical model version changes and existing snapshots no longer match current state under the new version
- **THEN** an operator SHALL be able to run a rebase that realigns snapshots to current state without generating conflicts from the realignment itself

### Requirement: Vanished field policy
When a previously mapped field is no longer present in a system's discovered schema, the default policy SHALL be to skip that field for the affected cycle and emit a warning, not to fail the flow (D10).

#### Scenario: Custom field removed by a system administrator
- **WHEN** a mapped field is absent from the source schema on a poll
- **THEN** that field SHALL be skipped for the cycle with a warning emitted, and the rest of the entity SHALL synchronize normally
