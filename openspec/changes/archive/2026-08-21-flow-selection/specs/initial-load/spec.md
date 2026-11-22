## Purpose

The backfill stops handing every connector an empty scope. A flow declares what each side's pass covers (`flow-selection`), and the load passes that declaration through instead of a constant.

## MODIFIED Requirements

### Requirement: Resumable initial-load job

Initial load SHALL run as a self-rescheduling task that persists its cursor in `load_progress`, rather than as a single long-running transaction, so it survives process restart and node handoff (D36). `load_progress` SHALL be keyed by `(flow_id, entity_type, side, scope)`. The `side` is part of the key because a flow reads *both* of its systems — the source side to load it, the counterpart side to index it for matching — and a pass that resumed at the other side's cursor would skip records silently. D78 states the key as `(flow_id, entity_type, scope)`; that is the key of a pass over one system, and `docs/sync-platform-requirements-v2.0.md` should carry the side as well, for `watermark` no less than for `load_progress`, since steady-state polling reads both sides too.

The `entity_type` in that key SHALL name a selection the flow addresses, not a type an external system recognizes (`flow-selection`). A flow has exactly one scope per entity type and side until `multi-scope` makes several configurable, and the scope component of the key SHALL carry its default value, so no later re-keying is required.

The scope a pass hands its connector SHALL come from that entity type's declared selection for that side, and SHALL NOT be a constant chosen at the call site. A load that always enumerated everything would read records the flow never selected, and against a system holding more than one kind of record it would read every entity type's records once per entity type the flow declares — creating a pair for the same record under each of them.

The scope a pass was paged under SHALL be persisted with its cursor, and a pass whose declared selection is no longer the one its cursor was minted under SHALL re-enumerate that side from the beginning rather than resume. A cursor is only meaningful against the listing that produced it: an offset indexes a differently filtered list, and a keyset anchor sits past every newly covered record that sorts before it. The counterpart side's key index SHALL be discarded with its cursor, having been built by enumerating that side under the selection that no longer applies. Entity pairs already created SHALL NOT be affected: this decides what is read next, not what has already been synchronized.

#### Scenario: Node restarts mid-load

- **WHEN** the node running an initial-load task restarts before the load completes
- **THEN** the task SHALL resume from the persisted `load_progress` cursor rather than restarting from the beginning or losing the flow's load state

#### Scenario: The two sides of one entity type page independently

- **WHEN** a batch reads the source side and the counterpart side of the same entity type
- **THEN** each pass SHALL resume from its own persisted cursor, and neither SHALL resume from the other's position

#### Scenario: Cursor is committed per batch

- **WHEN** a batch of source records has been processed
- **THEN** the cursor SHALL be committed before the next batch is claimed, so an interruption costs at most the batch in flight and never the batches already applied

#### Scenario: Source side is enumerated through the contract's paging method

- **WHEN** an initial-load batch reads the next page of source records
- **THEN** it SHALL do so through `listChanged(scope, since, cursor?)` with `since` at the beginning of time — the one contract method that returns entities with their payloads and a resumable cursor — persisting that cursor as the batch's `load_progress` position, and SHALL NOT enumerate through `listIds` followed by a `get` per record

#### Scenario: A pass reads a side whose selection is declared

- **WHEN** a batch enumerates a side for an entity type whose configuration declares a selection for that side
- **THEN** the connector SHALL be handed that selection as its scope, and the pass SHALL enumerate only what the selection covers

#### Scenario: A selection is edited while its side's backfill is in flight

- **WHEN** a batch resumes a side whose declared selection is not the one the persisted cursor was paged under
- **THEN** the pass SHALL start that side from the beginning, and SHALL NOT hand the connector the new selection together with the old cursor

#### Scenario: A selection is edited on a side whose key index has been built

- **WHEN** the counterpart side's selection is edited after that side has been indexed for matching
- **THEN** the key index for that entity type SHALL be discarded and rebuilt under the declared selection

#### Scenario: A flow declares more than one entity type against one external system

- **WHEN** a flow declares two entity types whose sides are served by the same connector
- **THEN** each entity type's pass SHALL be bounded by its own selection, and a record covered by one entity type's selection SHALL NOT be loaded again under the other's
