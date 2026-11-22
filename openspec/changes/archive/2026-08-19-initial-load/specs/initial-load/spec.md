## Purpose

Defines bulk backfill of a newly activated flow as a resumable, cursor-tracked job — including how a source record is matched to an already-existing counterpart, and per-revision entity creation when the source exposes revision history.

## ADDED Requirements

### Requirement: Resumable initial-load job
Initial load SHALL run as a self-rescheduling task that persists its cursor in `load_progress`, rather than as a single long-running transaction, so it survives process restart and node handoff (D36). `load_progress` SHALL be keyed by `(flow_id, entity_type, side, scope)`; until `multi-scope` makes scopes configurable, a flow has exactly one scope per entity type and that key carries its default value, so no later re-keying is required. The `side` is part of the key because a flow reads *both* of its systems — the source side to load it, the counterpart side to index it for matching — and a pass that resumed at the other side's cursor would skip records silently. D78 states the key as `(flow_id, entity_type, scope)`; that is the key of a pass over one system, and `docs/sync-platform-requirements-v2.0.md` should carry the side as well, for `watermark` no less than for `load_progress`, since steady-state polling reads both sides too.

#### Scenario: Node restarts mid-load
- **WHEN** the node running an initial-load task restarts before the load completes
- **THEN** the task SHALL resume from the persisted `load_progress` cursor rather than restarting from the beginning or losing the flow's load state

#### Scenario: The two sides of one entity type page independently
- **WHEN** a flow's load pages its source side and, for matching, enumerates its counterpart side
- **THEN** each pass SHALL carry its own cursor, and neither SHALL resume from the other's position

#### Scenario: Cursor is committed per batch
- **WHEN** a batch of source records has been processed
- **THEN** the cursor SHALL be committed before the next batch is claimed, so an interruption costs at most the batch in flight and never the batches already applied

#### Scenario: Source side is enumerated through the contract's paging method
- **WHEN** an initial-load batch reads the next page of source records
- **THEN** it SHALL do so through `listChanged(scope, since, cursor?)` with `since` at the beginning of time — the one contract method that returns entities with their payloads and a resumable cursor — persisting that cursor as the batch's `load_progress` position, and SHALL NOT enumerate through `listIds` followed by a `get` per record

### Requirement: Initial load runs as a flow job under the flow's advisory lock
An initial-load batch SHALL run as a scheduled job of kind `INITIAL_LOAD` (`orchestration`'s closed set of lock-taking job kinds), holding the flow's advisory lock for the batch's duration and doing every `entity_pair` and `load_progress` write over the connection that holds it (D34). It SHALL NOT hold the lock across batches, and SHALL NOT arrange exclusivity of its own.

#### Scenario: Batch writes pairs on the lock-holding connection
- **WHEN** an initial-load batch creates or updates `entity_pair` rows for its flow
- **THEN** those writes SHALL be issued over the `DSLContext` the handler was handed, and no write to that flow's pairs SHALL be issued over any other connection

#### Scenario: Lock is released between batches
- **WHEN** a batch completes and the job reschedules itself for the next batch
- **THEN** the flow's advisory lock SHALL be released at the end of that batch, so other job kinds for the same flow can acquire it before the next batch begins

### Requirement: Matching rules are declared per flow and entity type
Initial-load matching SHALL be driven by rules the analyst declares in this capability's own `flow-config` section, at the entity-type level: one or more match keys, each an expression evaluated over a side's native representation, compared between the two sides. The core SHALL NOT infer a match key from field names, and SHALL NOT match on anything not declared. A flow whose configuration declares no match key for an entity type SHALL match only on `entity_pair` rows that already record both external ids — nothing else is a candidate (new decision, not yet in `docs/sync-platform-requirements-v2.0.md`; D20 and §7.7 presuppose matching without defining it, and both `docs/sync-platform-requirements-v2.0.md` and this rule should be reconciled when that doc is next revised).

#### Scenario: Flow declares a match key
- **WHEN** an entity type's `initialLoad` section declares a match key, and initial load reads a source record
- **THEN** the counterpart SHALL be sought by evaluating that key on both sides and comparing the results, and a record whose key evaluates to nothing SHALL be treated as having no candidate rather than matching every record whose key is also absent

#### Scenario: Match expressions are validated when the document is saved
- **WHEN** an analyst saves a flow configuration whose `initialLoad` section declares a match-key expression that does not compile
- **THEN** the save SHALL be rejected as a configuration violation of this section, on the same terms as `mapping-config`'s expressions (D11), rather than failing first inside a load batch

#### Scenario: No match key declared
- **WHEN** an entity type declares no match key and initial load reads a source record with no `entity_pair`
- **THEN** no candidate SHALL be sought, and the record SHALL be treated as unmatched

#### Scenario: Match key names a native field
- **WHEN** a match key is declared as a native field name of each side, rather than as an expression
- **THEN** that field SHALL be contributed to `flow-config`'s save-time mapped-field check through this section's `MappedFieldExtractor`, so a match key naming a field the external system no longer discovers is reported like any other vanished mapped field (D11)

#### Scenario: A named field's name is not valid expression source
- **WHEN** a match key names a native field whose name would parse as something else in the expression language — a hyphen, a dot, a leading digit, a keyword
- **THEN** the key SHALL be read from the record as the field of that name, and SHALL NOT be compiled or evaluated as an expression: the two declaration forms have two evaluation paths, and a name silently read as an arithmetic expression or an object path evaluates to nothing on every record, which the load reads as "no counterpart" and answers by duplicating the whole side

#### Scenario: A composed key fails to evaluate on one record
- **WHEN** an expression key throws at evaluation time on a record — an unresolved value, a function applied to a value it cannot take — during either the index pass or the matching pass
- **THEN** an incident classified `TRANSFORM_ERROR` SHALL be raised for that record, the record SHALL be treated as carrying no value for that key, and the batch SHALL continue and commit its cursor; the failure SHALL NOT escape the batch, which would abort it before its cursor is committed and have every later batch fail on the same page

#### Scenario: Match key is declared as an expression
- **WHEN** a match key composes several native values into one comparable key and is therefore declared as an expression
- **THEN** the expression SHALL be compiled at save time, and the section SHALL contribute no native field for it to the mapped-field check — a documented limit of this form of the key, not a silent gap: an analyst who wants the check declares the key as a field name

### Requirement: Counterpart candidates come from a load-time key index
Matching SHALL find a source record's candidates through an index of the counterpart side's match keys, built by the load itself. The connector contract offers no query-by-value method — `get` addresses one record by id, `listChanged` and `listIds` enumerate — so a load whose entity type declares a match key SHALL enumerate the counterpart side once, persist `(flow_id, entity_type, side, key) -> external_id` for every record it sees, and match against that index rather than re-scanning the counterpart side per source record. The index SHALL be built as a phase of the same job, cursor-tracked in `load_progress` like the load's own pass, and SHALL be discarded once the load completes: it is derived data, and a pair that outlives the load is `entity_pair`'s row, not an index entry (new decision, not yet in `docs/sync-platform-requirements-v2.0.md`).

#### Scenario: Load with a declared match key begins
- **WHEN** initial load starts for an entity type that declares a match key
- **THEN** the counterpart side SHALL be enumerated once into the key index before that entity type's source records are matched, and the enumeration SHALL be resumable from its own persisted cursor

#### Scenario: Source record is matched
- **WHEN** a source record's match key is evaluated during the load
- **THEN** its candidates SHALL be exactly the index entries recording that key on the counterpart side, and the counterpart side SHALL NOT be re-enumerated or re-queried for that record

#### Scenario: Load completes
- **WHEN** an entity type's initial load reaches its final cursor position
- **THEN** that entity type's key index SHALL be discarded, and steady-state matching SHALL NOT depend on it

#### Scenario: The batch that drained the source side did not survive to discard the index
- **WHEN** a later batch finds an entity type's source side already drained
- **THEN** it SHALL discard that entity type's key index too, rather than only the batch that drained the side doing so: the cursor commit and the discard are separate writes on an autocommit connection, and a discard reachable only from the draining batch is one a crash between them skips for ever

#### Scenario: Entity type declares no match key
- **WHEN** an entity type declares no match key
- **THEN** no index SHALL be built and the counterpart side SHALL NOT be enumerated for matching

### Requirement: Match-only mode
Initial load SHALL support a "match only, don't create" mode, declared per entity type in this capability's `flow-config` section, for flows where the target-side data already partially exists: matching records are paired but unmatched source records do not trigger entity creation (D20).

#### Scenario: Flow configured with match-only mode
- **WHEN** a flow's initial load runs with match-only mode enabled and a source record has no corresponding target-side match
- **THEN** the source record SHALL NOT cause a new entity to be created in the target system

#### Scenario: Match-only pairs an existing counterpart
- **WHEN** match-only mode is enabled and a source record's match key identifies exactly one target-side counterpart
- **THEN** an `entity_pair` SHALL be created in `PENDING` for the two existing records, resolving like any other pair created from a match (`entity-pair-lifecycle`)

### Requirement: Incremental sync is not gated on initial-load completion
Incremental sync for a flow SHALL NOT be gated on that flow's initial load having completed: the two run interleaved, at the granularity of the flow's advisory lock, so a poll cycle for a flow whose load is still mid-cursor is scheduled and executed on the same terms as for any other flow (§7.7, D34).

#### Scenario: Incremental cycle is due while initial load is still running
- **WHEN** a flow's initial load has not yet reached its final cursor position and an incremental sync cycle for the same flow becomes due
- **THEN** that cycle SHALL be scheduled and SHALL run as soon as it acquires the flow's lock — at the latest after the batch in flight releases it — and SHALL NOT be suppressed, deferred or deleted on the grounds that initial load is unfinished

#### Scenario: Batch duration is bounded so polling is not starved
- **WHEN** initial load is running continuously for a flow, rescheduling itself batch after batch
- **THEN** each batch SHALL be bounded (by record count, elapsed time, or both) so that the flow's poll cycles keep acquiring the lock, and initial load SHALL NOT starve them by re-acquiring it without interruption

#### Scenario: One entity's history is deeper than the batch bound
- **WHEN** a single entity's revision history would take more writes than the batch's revision bound allows
- **THEN** the replay SHALL apply what the bound allows and yield, leaving the pair in `PENDING` with its progress row recording where it stopped, and a later batch's resume pass SHALL continue it: the record-count and elapsed-time bounds are checked between records and pages, so without this one entity could hold the flow's advisory lock for as long as its whole history takes to write

#### Scenario: The resume pass is bounded in the same unit as the batch
- **WHEN** a batch runs its resume pass before loading
- **THEN** the pass SHALL count against the batch's budget in entities, the unit the budget is expressed in, and SHALL stop at the batch's deadline like any other pass — a pass that spent the record budget in revisions would take the load's own pass down with it

### Requirement: Ambiguous match candidates raise an incident
When initial-load matching finds more than one candidate match for a single source record, the platform SHALL raise an incident with classifier `MATCH_AMBIGUOUS` (D70) and SHALL NOT auto-create the entity pair (§7.7). Until `operator-console` ships `sync_incident`, the incident SHALL be carried on the batch's outcome and logged; this capability SHALL NOT build an incident store of its own.

#### Scenario: Source record matches more than one target-side candidate
- **WHEN** initial-load matching for a source record identifies more than one target-side counterpart by the declared match key
- **THEN** an incident classified `MATCH_AMBIGUOUS` SHALL be raised and no `entity_pair` SHALL be created automatically for that record

#### Scenario: Load continues past an ambiguous record
- **WHEN** an ambiguous match is detected mid-batch
- **THEN** the batch SHALL continue with the remaining records and advance its cursor past the ambiguous one, so a single unresolvable record does not stall the flow's whole backfill

#### Scenario: Two source records match one counterpart
- **WHEN** a source record's match key identifies exactly one counterpart, and that counterpart is already paired with another record of the same flow and entity type
- **THEN** the second pair SHALL be refused as F13's per-side uniqueness requires, an incident classified `MATCH_AMBIGUOUS` SHALL be raised for that record, and the batch SHALL continue — the refusal SHALL NOT escape the batch, which would leave the entity type's load re-reading and failing on the same page indefinitely

### Requirement: A pair is reserved before its counterpart is created
Before calling the connector's `create`, initial load SHALL commit an `entity_pair` row in `PENDING` naming the source record's side only, leaving the counterpart's `external_id` null, and SHALL record the returned id on that same row after `create` returns. `entity_pair` permits this: the two side columns are nullable and their uniqueness indexes treat nulls as distinct, precisely so a pair whose counterpart does not exist yet can be recorded. Creating first and recording afterwards SHALL NOT be permitted: an external `create` is not covered by the batch's transaction, so a crash between the two would leave an entity in the target system that no pair names, and the resumed batch would create it a second time.

#### Scenario: Counterpart is created during a batch
- **WHEN** initial load creates a counterpart for an unmatched source record
- **THEN** the pair SHALL exist in `PENDING` with the source side recorded and the counterpart side null before the connector's `create` is called, and the counterpart's id SHALL be written to that row once `create` returns

#### Scenario: Process dies between the create call and recording its result
- **WHEN** a batch is interrupted after `create` succeeded at the external system but before the returned id was recorded
- **THEN** the resumed load SHALL find that record's pair already present with a null counterpart side and SHALL NOT issue a second `create` for it: it SHALL reconcile the pair — locating the created entity through the entity type's match key where one is declared — and SHALL raise an incident for operator resolution where the entity cannot be located, so a duplicate is never created silently

#### Scenario: The counterpart's id is recorded before anything is applied on top of it
- **WHEN** a creation replays a source's revision history, so that revisions are applied to the counterpart after it exists
- **THEN** the returned id SHALL be recorded on the pair as soon as `create` returns and before the next revision is applied, never at the end of the replay: a pair naming no counterpart is the one state the resume pass cannot act on, and — since matching never reads that record again — an interruption mid-replay would otherwise leave the counterpart at an intermediate revision permanently

#### Scenario: Creation fails before anything is written to the target system
- **WHEN** a creation fails before its `create` call is issued — the source cannot be read, the target's circuit is open, the deployment has no creation path wired
- **THEN** the reserved pair SHALL be released rather than left behind, and the failure SHALL travel to the batch's retry tiers (D35) so the record is read and created on a later batch; it SHALL NOT be reported as `CREATE_UNCONFIRMED`, which would send an operator looking for an entity that does not exist while the source record is never loaded again

### Requirement: Links are attached by a phase of the load, and a waiting pair is carried to completion by it
An entity the load creates SHALL be created without its links and given them by a phase of the same load (D29, D31, `links-attachments`). That phase SHALL run for an entity type once its records have been read: a link inside that entity type then has a counterpart to point at, while a link into an entity type still loading does not, and the pair waits (F11).

A pair the load defers SHALL be resumed and completed by the same load rather than left for steady state: as the record it waits on is loaded later in the load, the wait ends, the pair returns to the state it was deferred from, and a later batch of the same load attaches its links. An entity type's initial load SHALL NOT be reported complete while its records are still missing links or while pairs it deferred are unresolved — the source cursor draining means every record was read, not that every record was loaded.

The links a creation left out SHALL be recorded from the state the load actually applied, in the same unit of work as the creation (D34), rather than re-read from the source when the phase runs: a second read would see whatever the record looks like by then and attach a link the creation never had.

#### Scenario: Child record is loaded before its parent
- **WHEN** initial load reaches a record whose link names another record of the same entity type that has not been read yet
- **THEN** the entity SHALL be created without that link, and the link SHALL be attached once the entity type's records have been read — naming the parent as the target system knows it

#### Scenario: The awaited entity belongs to an entity type still loading
- **WHEN** the link phase reaches an entity whose link names a record with no pair in this flow
- **THEN** the pair SHALL be deferred rather than written with a broken link, and the load SHALL continue with the remaining entities

#### Scenario: The awaited entity is loaded later in the same load
- **WHEN** a later pass of the same load creates the pair a deferred pair was waiting on, and that resolves its last wait
- **THEN** the deferred pair SHALL return to the state it was deferred from and its links SHALL be attached within the same load, not by a steady-state cycle

#### Scenario: Load reaches its final cursor with pairs still deferred
- **WHEN** an entity type's load reaches its final cursor position while pairs it deferred remain unresolved, or while entities it created are still missing links
- **THEN** the load SHALL NOT be reported complete, and those pairs SHALL keep being resumed until they resolve or their deferral TTL expires (D30)
### Requirement: Revision-capable connector methods consumed for creation
When a connector declares `supportsRevisions=true` in its `capabilities`, entity creation SHALL use the connector's `listRevisions` and `getAtRevision` methods to enumerate and fetch revision history (D83). The methods themselves, their ordering guarantees and the `sinceRevision` hint are defined by this change's delta on `connector-contract`; this capability consumes them and adds no contract surface of its own.

#### Scenario: Creating an entity from a revision-capable connector
- **WHEN** a connector reports `supportsRevisions=true` for the entity type being created
- **THEN** entity creation SHALL call `listRevisions` and `getAtRevision` to obtain the entity's revision history rather than only its current state

### Requirement: Entity creation replays revision history in order
When the source connector supports revisions, entity creation SHALL proceed by applying the entity's revisions in chronological order: the first revision creates the entity in the target system, and each subsequent revision applies as a separate update. Creating the entity directly at the latest revision's state SHALL NOT be permitted, whether during initial load or upon discovering a new entity in steady state (D84, F17).

#### Scenario: Creating an entity with three recorded revisions
- **WHEN** entity creation begins for a source entity that has three revisions and the connector supports revisions
- **THEN** the target entity SHALL be created from the first revision's state, then updated twice more — once per remaining revision, in chronological order — and SHALL NOT be created directly with the third (latest) revision's state

#### Scenario: New entity discovered during steady-state incremental sync
- **WHEN** an incremental sync cycle discovers a source entity with no existing `entity_pair`, and the connector supports revisions for that entity type
- **THEN** creation of the corresponding target entity SHALL go through the same per-revision replay as initial load, not a single latest-state create

#### Scenario: Pair stays PENDING for the duration of the replay
- **WHEN** a pair's creation is spread over several revisions, across batches or a restart
- **THEN** the pair SHALL remain in `PENDING` until the last revision is applied, and SHALL resolve to `SYNCED` only then (`entity-pair-lifecycle`, D12, D84) — replay SHALL NOT introduce a state of its own

### Requirement: Revision metadata carried via configured mapping
Each revision's original metadata (author, change date) SHALL reach target fields through intermediate business logic (F4) the analyst configures, reading it from the revision's native payload as an ordinary native value; the core SHALL NOT pre-design canonical fields for this metadata, and SHALL NOT add a revision-specific binding to the mapping expression context (D85, D100, D104).

#### Scenario: Analyst maps revision author to a target field
- **WHEN** a flow's mapping configuration defines an expression that reads a revision's author from that revision's native payload into a target field
- **THEN** each applied revision's update SHALL populate that target field from that revision's own author metadata, using the mapping the analyst configured and the same expression surface every other field uses

### Requirement: Resumable revision-transfer progress
Revision-transfer progress SHALL be persisted per entity in `revision_replay_progress`, keyed `(flow_id, entity_type, external_id)` and carrying `last_applied_revision`, updated after each successfully applied revision and resumable after a restart (D86). The record SHALL survive the completion of creation rather than being deleted, so `revision-replay-steady-state` reuses it instead of defining a second one.

#### Scenario: Restart during per-revision creation
- **WHEN** the process restarts after applying some but not all of an entity's revisions during creation
- **THEN** revision transfer for that entity SHALL resume from the persisted `last_applied_revision` rather than reapplying already-applied revisions or restarting from the first revision

#### Scenario: Persisted revision no longer exists at the source
- **WHEN** replay resumes and `last_applied_revision` is absent from the history the connector now returns, because the external system pruned it
- **THEN** replay SHALL NOT restart from the first revision or jump to the latest state: the pair's creation attempt SHALL fail with an incident classified `REVISION_REPLAY_BLOCKED` (D114), moving the `PENDING` pair to `ERROR` with the cause recorded, so the discrepancy is visible rather than silently resolved. D114 parks such a pair in `NEEDS_ATTENTION`; D12 draws that state from `SYNCED` alone and a pair mid-creation has never been there, so `ERROR` — the parked state `PENDING` does reach, and the one D69's retry reads — is used until D12 is extended

#### Scenario: A resumed replay fails on a transient connector error
- **WHEN** a resumed replay fails on a timeout, a 5xx, a rate-limit rejection or an open circuit
- **THEN** the pair SHALL be left where it is, with its progress row unchanged and no incident raised, and the failure SHALL travel to the retry tiers (D35): a transient failure SHALL NOT park the pair, which would turn an ordinary network failure into a state an operator has to clear by hand

#### Scenario: A resumed replay applies the last revision
- **WHEN** the resume pass applies the last revision of an entity whose creation was interrupted
- **THEN** it SHALL finish that pair's creation as an uninterrupted creation would: the pair's snapshot SHALL be written from the last applied revision's state (D87) and the pair SHALL resolve from `PENDING` to `SYNCED`; leaving it in `PENDING` would strand it, since no later pass reads that record again

### Requirement: Transition to three-way comparison after full replay
After the last revision has been applied, the pair SHALL transition to ordinary three-way comparison, with its snapshot built from the last applied revision's state; intermediate revisions SHALL NOT be represented in the snapshot (D87).

#### Scenario: Last revision applied during creation
- **WHEN** the final revision in an entity's history has been applied to the newly created target entity
- **THEN** the pair's snapshot SHALL be built from that final revision's state, and subsequent sync cycles SHALL use ordinary three-way comparison against it, with no separate record of the intermediate revisions in the snapshot

### Requirement: Fallback for connectors without revision support
When the source connector reports `supportsRevisions=false`, or does not declare the capability at all, entity creation behavior SHALL be unchanged from current-state-only transfer (D2, D88).

#### Scenario: Connector without revision capability
- **WHEN** a connector for an entity type does not declare `supportsRevisions=true`
- **THEN** entity creation SHALL transfer only the entity's current state, with no per-revision replay attempted

### Requirement: History depth factored into load duration and rate-limit budget
Initial-load progress reporting SHALL account for the fact that revision history depth multiplies the number of writes made to the target system: remaining work SHALL be expressed in writes, not entities, wherever the connector supports revisions (D89). Backoff under an external system's rate limit SHALL remain the connector's existing throttling, backoff and circuit breaker (D19) — initial load is the only place where adaptation to load is permitted at all (D61), and it SHALL add no second adaptive mechanism, and no pacing scheme, of its own.

#### Scenario: Progress reported for a revision-capable source
- **WHEN** initial-load progress is published for a flow whose source connector supports revisions
- **THEN** the figure SHALL be based on one target-system write per applied revision, not one write per entity

#### Scenario: Target system rate-limits the load
- **WHEN** the target system responds with rate-limit signals while an initial-load batch is writing
- **THEN** the connector's own backoff SHALL absorb it, and initial load SHALL NOT implement a competing throttle, interval adjustment or pacing scheme
