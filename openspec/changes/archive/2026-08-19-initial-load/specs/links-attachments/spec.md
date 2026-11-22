## Purpose

The link half of `links-attachments`, landing here because a backfill cannot be written without it.

An entity created during a backfill carries links, and a link is the one field whose value is another record's identity. Written at creation it would carry the *source* system's id — a reference to whatever that id happens to name in the target system, or to nothing — and two entities linking to each other could not be created at all, since whichever went first would have nothing to point at. So `initial-load` needs the create-without-links ordering (D29), the phase that attaches them (D31), the translation of a target id into the counterpart's, and the `pending_operation` rows a pair waits on while a target has not been loaded yet (F11, D28). `entity-pair-lifecycle` shipped its `DeferredOperations` interface against a store that refused every call, precisely so that table could be added under it rather than forked beside it.

What stays with `links-attachments`: attachments and comments, their content-hash deduplication and collection merge, link cardinality's merge strategies (D107), and the TTL alert an expired wait raises through `operator-console`.

## ADDED Requirements

### Requirement: Entity links synchronize with deferral on incomplete dependency
Entity links SHALL synchronize between paired entities. When a link operation's dependency — a pair for the linked entity — is not yet available, the operation SHALL be deferred rather than failed or dropped (F11). Deferral SHALL be recorded as a `pending_operation` row, and recording one SHALL put the affected pair into `DEFERRED` through `entity-pair-lifecycle`'s entry point, which owns that coupling (D12). The row SHALL name the flow it belongs to, so that ending a wait is a lookup by flow and dependency rather than a scan of one flow's pairs.

A link set SHALL be attached whole or not at all: attaching the targets that resolve and waiting on the rest would write a set the source never had, and for a `cardinality: many` field the difference reads to every later comparison as a member the other side removed.

A deferred operation SHALL be recorded only for a pair in `PENDING`, `SYNCED` or already in `DEFERRED` — the first two being the states the transition into `DEFERRED` is made from (D12), the third being a pair that simply accumulates a further dependency. A pair parked in `NEEDS_ATTENTION`, `ERROR`, `SKIPPED` or `DELETED` is waiting on something other than a dependency, and the state machine rejects the transition by raising rather than ignoring it.

#### Scenario: Link target has no pair yet
- **WHEN** an entity's link names a record that has no `entity_pair` in this flow
- **THEN** the link SHALL NOT be written, the pair SHALL enter `DEFERRED`, and what it is waiting for SHALL be recorded rather than re-derived later

#### Scenario: The affected pair is parked rather than in flight
- **WHEN** a link operation on a pair in `ERROR` or `NEEDS_ATTENTION` cannot complete because the linked entity has no pair yet
- **THEN** no `pending_operation` SHALL be recorded for that pair and it SHALL remain in the state it was parked in, rather than being moved into `DEFERRED`

### Requirement: A link is written as the counterpart's identifier, resolved through the pair
A link SHALL be written to the target system as the identifier that system knows the linked record by, obtained from the linked record's `entity_pair` (F13) — never as the identifier the source system uses. The lookup SHALL be by flow, entity type and side, the three that make pair identity unique, with the entity type taken from the link field's `targetEntityType` (`mapping-config`).

A pair that exists but names no counterpart yet SHALL count as unresolved, exactly as no pair at all does: its creation was interrupted or is still running, and the link has as little to point at either way.

#### Scenario: Two systems name one record differently
- **WHEN** a record's link names `EXT-7` on the side it was read from, and that record's pair names `own-3` on the other side
- **THEN** the link written to the target system SHALL name `own-3`

#### Scenario: The linked record's creation has not been confirmed
- **WHEN** a link names a record whose pair exists but carries no counterpart id
- **THEN** the link SHALL be treated as unresolved and the linking pair SHALL wait, rather than a link being written to a record the target system may not hold

### Requirement: Deferred operations resume on the dependency-appeared event, applied by the owning flow's job
A deferred operation SHALL resume because its awaited dependency was recorded as available. A scheduled recheck SHALL NOT be the resumption trigger: no cycle SHALL re-probe a dependency to decide whether to resume (D28).

Applying the resumption — the write to the affected pair — SHALL be done by a job of the flow that owns that pair, holding that flow's advisory lock (D34): within the same job when the dependency appeared inside it, and otherwise on that flow's next job. Recording a dependency as available SHALL write no `entity_pair` row of its own, so that a job holding one flow's lock never writes another flow's pairs however promptly it observed the dependency.

#### Scenario: Dependency appears inside the same flow's job
- **WHEN** the record a deferred pair was waiting on is created by the same flow's job that holds that flow's lock
- **THEN** the wait SHALL end within that same job, as a consequence of the record being created rather than of a recheck, and the pair SHALL return to the state it was deferred from

#### Scenario: A wait that was abandoned is not revived
- **WHEN** the awaited record arrives after the pair's wait was closed as abandoned by TTL expiry (D30)
- **THEN** no wait SHALL end and the pair SHALL stay where expiry put it, since resumption acts only on a pair in `DEFERRED`

### Requirement: Entities are created without links, links attached in a second pass
When an entity is created, it SHALL be created without its links; the links SHALL be attached by a subsequent pass. This ordering SHALL apply regardless of whether the created entities' links reference each other cyclically (D29).

#### Scenario: Two entities link to each other
- **WHEN** two entities being created for the first time each hold a link to the other
- **THEN** both SHALL be created without the mutual link, and both links SHALL be established afterwards — neither creation waiting on the other

#### Scenario: An entity with no links
- **WHEN** an entity whose mapping declares link fields is created from a record that names none
- **THEN** nothing SHALL be queued for the attachment pass on its behalf

### Requirement: Links form a separate phase of initial load
Link synchronization SHALL be treated as a phase of initial load distinct from entity creation, running for an entity type once its records have been read — at which point a link inside that entity type has a counterpart to point at, while a link into an entity type still loading does not and waits (D31). The scheduling, bounding and resumability of that phase are `initial-load`'s.

#### Scenario: Initial load processes an entity type with links
- **WHEN** initial load runs for an entity type whose fields include one or more link fields
- **THEN** entity creation SHALL complete as its own phase before the link phase attaches links, consistent with the create-without-links-then-attach ordering
