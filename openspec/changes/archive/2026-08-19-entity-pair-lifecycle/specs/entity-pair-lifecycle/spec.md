## Purpose

Defines `entity_pair` as the persistent 1:1 identity between a record in the own system and its counterpart in an external system, and the state machine every other capability drives transitions on.

## ADDED Requirements

### Requirement: entity_pair identity is always 1:1
An `entity_pair` SHALL represent exactly one record in the own system linked to exactly one record in an external system. The cardinality of an individual link field on the entity SHALL be a property of that field's configuration, not of pair identity (F13).

Identity SHALL be guarded structurally rather than by convention: within one flow and entity type, at most one pair SHALL name a given record on a side, and each of the two sides SHALL be guarded independently. A pair whose counterpart does not exist yet names no record on that side, and any number of such pairs SHALL coexist; what SHALL NOT coexist is two pairs naming the same existing record.

#### Scenario: Multi-valued link field does not multiply pair identity
- **WHEN** an entity carries a link field configured with `cardinality: many` (defined by the `links-attachments` capability) referencing several other entities
- **THEN** the entity's own `entity_pair` SHALL still be exactly one record, and the multiple link targets SHALL be represented as field content on that single pair, not as multiple pairs

#### Scenario: A second pair for a record that already has one
- **WHEN** a candidate pair would name, on either side, a record that an existing pair of the same flow and entity type already names
- **THEN** it SHALL be refused rather than stored, so one record never ends up with two pairs — while pairs whose counterpart does not exist yet SHALL still coexist freely

### Requirement: entity_pair state machine has exactly seven states
`entity_pair` SHALL be a state machine with exactly these states: `PENDING`, `SYNCED`, `NEEDS_ATTENTION`, `DEFERRED`, `DELETED`, `ERROR`, `SKIPPED` (D12). No other state SHALL exist, and a pair SHALL be in exactly one state at any time.

#### Scenario: New candidate pair is created in PENDING
- **WHEN** the engine identifies a new candidate pair during initial load or steady-state discovery — either a match between a record in the own system and an already-existing record in an external system, or a record on one side whose counterpart does not exist yet and has to be created
- **THEN** an `entity_pair` SHALL be created in state `PENDING`, and which of the two origins it has SHALL NOT change the states or transitions available to it

### Requirement: No state-machine transition removes an entity_pair row
No transition of the state machine SHALL remove an `entity_pair` row. Every state, including `DELETED`, SHALL remain a queryable record for incident analysis (D12): a pair whose row vanished on deletion would be indistinguishable from a pair the platform never saw.

The scope of this requirement is the state machine, which is what D12 constrains. Purging a tombstone once its configured retention period has elapsed (D23) is not a transition of this machine and is not owned here — it is a separate lifecycle step belonging to `deletions`, which runs it off the transition path (and, like any other `entity_pair` mutation, from inside its flow's locked job). `DELETED` is a resting state of this machine, not a countdown this capability implements.

#### Scenario: Pair reaches DELETED and remains queryable
- **WHEN** an `entity_pair` transitions into state `DELETED`
- **THEN** the row SHALL continue to exist and SHALL remain readable through the same query surface as any other state

#### Scenario: A retention purge is not reached through a transition
- **WHEN** `deletions` purges a tombstoned pair whose retention period has elapsed (D23)
- **THEN** it SHALL do so as its own lifecycle step, and no transition defined by this capability SHALL be the thing that removes the row

### Requirement: PENDING resolves to SYNCED, SKIPPED, or ERROR
A `PENDING` pair SHALL transition to exactly one of `SYNCED` (the pair synchronized successfully), `SKIPPED` (a configured skip rule fired), or `ERROR` (the attempt failed) (D12). Success SHALL mean successful synchronization, not creation specifically: a pair whose two records already existed and were matched resolves to `SYNCED` without anything being created, as does a pair populated by per-revision replay (D84).

#### Scenario: Counterpart is created successfully
- **WHEN** a `PENDING` pair's initial creation on the counterpart side completes successfully
- **THEN** the pair SHALL transition to `SYNCED`

#### Scenario: Both records already existed and were matched
- **WHEN** a `PENDING` pair was created from a match between two already-existing records, and their first reconciliation completes successfully with nothing created on either side
- **THEN** the pair SHALL transition to `SYNCED` on the same terms as a pair whose counterpart was created

#### Scenario: Skip rule fires during creation
- **WHEN** a `PENDING` pair matches a configured skip condition before creation is applied
- **THEN** the pair SHALL transition to `SKIPPED` instead of being created on the counterpart side

#### Scenario: Creation fails
- **WHEN** a `PENDING` pair's creation attempt on the counterpart side fails
- **THEN** the pair SHALL transition to `ERROR`

### Requirement: SYNCED tolerates unconflicted single-side change
A pair in `SYNCED` SHALL remain in `SYNCED` when a change on exactly one side is applied to the other side without conflict (D12).

#### Scenario: One side changes, no conflict
- **WHEN** a `SYNCED` pair observes a change on exactly one side relative to the persisted snapshot, and that change is applied to the other side without a conflicting change
- **THEN** the pair SHALL remain in `SYNCED`

### Requirement: A directional skip rule suppresses only the operation it names
When a skip rule's decision suppresses an operation on a pair, only the operation in the direction that rule declares SHALL be suppressed. Processing in the opposite direction on an already-existing pair SHALL continue unaffected. Suppression SHALL move a pair's state in exactly one case — a `PENDING` pair whose creation is what the rule suppresses goes to `SKIPPED` — and in every other case the pair SHALL stay in the state it is in: suppressing a write on an existing pair is not an event of the state machine (D106). Evaluating the rule and producing the decision belongs to `mapping-config`; acting on it at the moment an entity would be created or written belongs here.

A suppressed operation SHALL NOT advance the pair's persisted snapshot for the direction it was suppressed in. What was not propagated therefore stays an outstanding change: every later cycle re-detects it and re-offers it, and it reaches the counterpart on the first cycle on which the rule no longer matches, with no operator action and no state transition. Advancing the snapshot would record as applied a change that never left the platform, and the two sides would stay divergent until the record happened to be edited again — while `docs/sync-platform-mapping-examples.md` §9.7 promises the opposite for a suppressed creation, and owes the same to a pair that already exists. Snapshot advancement is `change-detection`'s to implement; this is the constraint it implements it under.

#### Scenario: Outbound creation suppressed while an inbound change is still applied
- **WHEN** a rule declaring `appliesTo: toExternal` matches a record, and a change arrives from the external system on an already-existing pair of the same flow
- **THEN** the outbound creation SHALL be suppressed while the inbound change SHALL be applied to that pair as usual

#### Scenario: An outbound update is suppressed on a pair that is already SYNCED
- **WHEN** a rule declaring `appliesTo: toExternal` starts matching a record whose pair is already `SYNCED` — the record was moved back to `draft` after the pair had been created (§9.7) — and the own system then changes that record
- **THEN** the outbound update SHALL be suppressed, the pair SHALL stay in `SYNCED`, and the pair's snapshot SHALL NOT advance for that direction, so the accumulated change is applied to the external system on the first cycle on which the rule no longer matches

#### Scenario: A rule that could not be evaluated does not silently suppress
- **WHEN** a skip rule cannot be evaluated at all for a record — an unmapped value or user inside its condition, or a condition that failed on this record's data
- **THEN** the operation SHALL proceed rather than being suppressed, and the incidents carried on the decision SHALL be passed on unchanged to the platform's incident surface rather than discarded

The incident surface itself — the `sync_incident` record, its classifier and its alerting — belongs to `operator-console` and does not exist yet. Until it lands, this capability SHALL carry those incidents on the operation's outcome and log them; it SHALL NOT invent a second incident store of its own.

### Requirement: A SKIPPED pair returns to PENDING when its rule stops matching
A pair in `SKIPPED` SHALL return to `PENDING` on the first cycle on which the skip rule that suppressed it no longer matches the record, so that the suppressed operation proceeds without any operator action (D12, F4, D106).

This transition resolves a contradiction found while specifying this capability: diagram 4 drew `SKIPPED` with no outgoing transition, while `docs/sync-platform-mapping-examples.md` §9.7 requires creation in the external system to happen "on the next cycle" once the record leaves `draft`, and both cannot hold for a pair that reached `SKIPPED`. It was resolved in favour of §9.7 and carried into the requirements doc as D12's eighth transition (v2.10), so this requirement now restates D12 rather than extending it.

A `SKIPPED` pair SHALL be re-evaluated on the cycle whose change set contains its record. A pair whose record did not change SHALL additionally be re-evaluated once the configuration its suppressing rules were evaluated under has been superseded: a pair SHALL record the flow's configuration version at the moment it enters `SKIPPED`, and a tick of that pair's own flow SHALL re-evaluate every `SKIPPED` pair of the flow whose recorded version differs from the version that tick is running under (D69). Outside those two triggers a `SKIPPED` pair SHALL NOT be re-evaluated, so the recurring cost is the size of the change set rather than the size of the suppressed population.

The second trigger is deliberately written against the configuration version a tick is actually running under, not against the save event, because the platform does not deliver the save event to a running flow: F12 and D81 are not implemented, and a running deployment observes a configuration edit only after a restart. The tick that first sees a superseded version is therefore the first tick after the deployment picked the edit up, and the requirement stays correct unchanged once runtime reload lands. A change in the *reference data* a rule reads — the user directory, the schema cache — is the same D69 cause-fix signal that reopens incidents; its delivery belongs to `operator-console` and SHALL NOT be reinvented here. Until it lands, a rule whose reference data changed without a configuration edit takes effect when its record next appears in a change set.

#### Scenario: Record leaves the state its skip rule matched on
- **WHEN** a pair in `SKIPPED`, suppressed by a rule such as `fields.status = 'draft'` with `appliesTo: toExternal`, appears in a later cycle's change set and that rule no longer matches
- **THEN** the pair SHALL return to `PENDING` and resolve from there like any other `PENDING` pair, with no operator action

#### Scenario: The rule itself changes while the record does not
- **WHEN** the skip rule that suppressed a pair is edited, and a tick of that pair's own flow later runs under a configuration version later than the one recorded on the pair, while the record itself never changed
- **THEN** that tick SHALL re-evaluate that flow's `SKIPPED` pairs (D69), and every pair whose rules no longer match SHALL return to `PENDING`

### Requirement: Unresolved conflict escalates to NEEDS_ATTENTION
A `SYNCED` pair SHALL transition to `NEEDS_ATTENTION` when a conflict is detected that automatic resolution does not settle (D12).

#### Scenario: Conflict has no automatic resolution
- **WHEN** a `SYNCED` pair detects a conflict that the platform's automatic resolution mechanism cannot resolve
- **THEN** the pair SHALL transition to `NEEDS_ATTENTION` and SHALL remain there until an operator records a resolution

### Requirement: A synchronization failure moves a SYNCED pair to ERROR
A `SYNCED` pair SHALL transition to `ERROR` when an attempt to synchronize it fails for a reason outside the pair's own data — a rate limit, a permission denial, or a transform failure among them (D12, diagram 4). Classifying the failure belongs to the capability that raises it (`connector-contract` for the transport-level codes, `operator-console` for the incident taxonomy); this capability owns only the transition.

#### Scenario: Applying a change to the counterpart side fails
- **WHEN** applying a change to a `SYNCED` pair's counterpart side fails because the external system rate-limits the write, denies permission, or the mapping transform raises
- **THEN** the pair SHALL transition to `ERROR`, from which the `ERROR → SYNCED` recovery applies once the cause is fixed and an automatic retry succeeds (D69)

### Requirement: A recorded deferred operation puts its pair in DEFERRED
A pair in `PENDING` or `SYNCED` SHALL transition to `DEFERRED` when a deferred operation is recorded for it — a `pending_operation` row of any dependency kind: an incomplete link (F11), a cross-flow lookup whose source is not ready (D93), or a cross-flow recompute (D101). The `pending_operation` table, its dependency kinds and its resumption mechanics belong to `links-attachments` and `cross-flow-dependencies`; this capability owns only the coupling between those rows and the pair's state, so that pair state and deferred operations do not describe the same wait in two independent ways (D12).

Those two are the only states the transition into `DEFERRED` is made from (D12, diagram 4). A pair already in `DEFERRED` SHALL accept further deferred operations — that is how a pair accumulates dependencies, and it is not a transition. A deferred operation SHALL NOT be recorded for a pair in any of the remaining four states. `NEEDS_ATTENTION`, `ERROR`, `SKIPPED` and `DELETED` are parked states: the pair is waiting on an operator resolution, a root-cause fix, a rule that stops matching, or nothing at all — not on a dependency, and the state machine would reject the transition. A reprocessing attempt on a parked pair that cannot complete for want of a dependency — the D69 automatic retry of an `ERROR` pair being the concrete case — SHALL leave the pair in the state it was parked in, to be attempted again later, rather than moving it to `DEFERRED` and overwriting the reason it was parked.

A pair SHALL leave `DEFERRED` for the state it was deferred from when every deferred operation recorded for it has been *resolved*, and not before: one resolved dependency out of several does not resume the pair. An operation closed as abandoned by TTL expiry SHALL NOT count as resolved for this rule — expiry takes the pair to `ERROR`, and clearing the pair's rows as part of that transition SHALL NOT be readable as "nothing left to wait for, resume." Resumption follows dependencies that appeared; expiry follows dependencies that never did.

#### Scenario: Dependency is incomplete
- **WHEN** processing a pair requires a dependency (such as a linked entity or a cross-flow value) that is not yet available, and a `pending_operation` is recorded for it
- **THEN** the pair SHALL transition to `DEFERRED` rather than failing or being skipped

#### Scenario: A dependency is missing while a parked pair is reprocessed
- **WHEN** the automatic retry of a pair in `ERROR` cannot complete because a dependency it needs is not available
- **THEN** no deferred operation SHALL be recorded for that pair and it SHALL remain in `ERROR`, to be retried again — it SHALL NOT be moved to `DEFERRED`

#### Scenario: One of two dependencies resolves
- **WHEN** a `DEFERRED` pair has two unresolved `pending_operation` rows and one of them resolves
- **THEN** the pair SHALL remain in `DEFERRED` until the other one resolves as well

### Requirement: A pair's state and its deferred operations change together
Where this capability writes both an `entity_pair` row and the deferred-operation rows behind it for one event — recording a deferral, and expiring one — the two writes SHALL be one unit of work. Half of either event is not a lesser version of it but a different, worse state than not having started.

The failure this rules out is specific. Resumption reads a `DEFERRED` pair with nothing unresolved as "every dependency appeared", so a pair left `DEFERRED` with its operations closed, or deferred with nothing recorded, is resumed by the next tick as though the dependency had arrived — and the platform writes the broken link (F11) that deferring it exists to avoid, with no `ERROR` and no D30 alert. The scope SHALL be taken on the connection the handler was handed, which is also the one holding the flow's advisory lock; a handler that already opened a transaction of its own SHALL be nested within, not replaced.

Where the two writes are nonetheless ordered, the order SHALL be the one whose torn outcome is recoverable: never a `DEFERRED` pair with no unresolved operations.

#### Scenario: The pair's transition fails after its dependency was recorded
- **WHEN** a deferral records its operation and the pair's transition to `DEFERRED` then fails
- **THEN** neither SHALL survive: the pair SHALL remain in the state it was in, with no operation recorded against it

#### Scenario: Abandoning an expiring pair's waits fails
- **WHEN** an expiry moves a pair to `ERROR` and closing its unresolved operations then fails
- **THEN** the pair SHALL remain `DEFERRED` with its operations unresolved, to be expired again on the next sweep — it SHALL NOT be left `DEFERRED` with nothing outstanding, which the next tick would resume as though the dependency had appeared

### Requirement: A pair can be deferred before its first successful synchronization
A `PENDING` pair SHALL transition to `DEFERRED` when its creation depends on something not yet available — the canonical case being an entity whose parent arrived later than the child, so the linked pair does not exist yet (F11). A pair deferred before it was ever synchronized SHALL NOT be resolvable to `SYNCED` directly: it SHALL return to `PENDING` and complete its creation from there (D12, requirements v2.11).

#### Scenario: Child arrives before its parent
- **WHEN** a new candidate pair in `PENDING` carries a link to an entity that has no pair in this flow yet
- **THEN** the pair SHALL transition to `DEFERRED` rather than being created with a broken link or moved to `ERROR`

#### Scenario: The parent appears
- **WHEN** the pair the deferred child was waiting on is created, and the child pair's last unresolved `pending_operation` resolves
- **THEN** the child pair SHALL return to `PENDING`, and SHALL resolve from there to `SYNCED`, `SKIPPED` or `ERROR` like any other `PENDING` pair

### Requirement: A resumed pair returns to the state it was deferred from
A pair leaving `DEFERRED` SHALL return to the state it was in when it was deferred — `PENDING` or `SYNCED` — recorded on the pair when it entered `DEFERRED`. Returning a pair deferred out of `PENDING` straight to `SYNCED` SHALL NOT happen: it would mark as synchronized a pair that was never created (D12).

#### Scenario: Pair deferred out of SYNCED resumes
- **WHEN** a pair that was in `SYNCED` when it was deferred has its last `pending_operation` resolved
- **THEN** it SHALL return to `SYNCED`

#### Scenario: Pair deferred out of PENDING resumes
- **WHEN** a pair that was in `PENDING` when it was deferred has its last `pending_operation` resolved
- **THEN** it SHALL return to `PENDING`, not to `SYNCED`

### Requirement: DEFERRED resumes on the dependency event, applied by the owning flow's next tick
A `DEFERRED` pair SHALL resume because its awaited dependency was recorded as available, not because a scheduled recheck of that dependency ran (D28). The transition itself SHALL be applied by a job of the flow that owns the pair, under that flow's advisory lock (D34) — on the same tick when the dependency appeared inside that flow's own job, and otherwise on that flow's next tick. No job of another flow SHALL write this pair, however promptly it observed the dependency: that would put an `entity_pair` write outside its flow's lock.

#### Scenario: Dependency appears inside the owning flow's own tick
- **WHEN** the dependency a `DEFERRED` pair was waiting on becomes available during a tick of the pair's own flow
- **THEN** the pair SHALL resume within that same tick, without waiting for a further scheduled cycle

#### Scenario: Dependency appears in another flow
- **WHEN** the dependency becomes available in another flow — a cross-flow lookup source whose snapshot was updated by that flow's tick — and that flow records the pair's `pending_operation` as resolvable
- **THEN** the deferred pair SHALL be resumed by the next tick of its own flow, and the observing flow's job SHALL NOT write the pair's row itself

#### Scenario: A cycle does not re-probe the dependency
- **WHEN** a cycle of the owning flow runs while a `DEFERRED` pair's dependency is still unavailable
- **THEN** that cycle SHALL NOT re-probe the dependency to decide whether to resume; resumption SHALL wait until the dependency's appearance is recorded (D28)

### Requirement: DEFERRED expires to ERROR after its TTL
A `DEFERRED` pair whose configured TTL elapses without the dependency resolving SHALL transition to `ERROR` (D12, D30). Expiry SHALL run as its own kind of flow job, scheduled by `orchestration` and holding the flow's advisory lock like every other job that mutates `entity_pair` rows (D34) — it SHALL NOT be a separate timer, scheduler or connection of this capability's own.

The TTL SHALL be a single per-flow parameter, declared in this capability's own `flow-config` section, and SHALL govern both the pair's stay in `DEFERRED` and the `pending_operation` rows that put it there (D30). No capability SHALL introduce a second TTL for the same wait: with two independent values, one and the same wait would be judged abandoned by one of them and still live by the other, and an operator would have to reconcile the two answers. The prohibition is on a second *value*, not on a pair whose other, younger waits are still running — that case is what the clock below defines.

A pair's TTL SHALL be reckoned from the oldest of its *unresolved* deferred operations, not from the moment the pair entered `DEFERRED`. A pair accumulates and sheds dependencies while it sits there — a second operation recorded after the pair was already deferred causes no transition, and the operation the pair was originally deferred on can resolve while that second one is still waiting — so a clock started at the entry into `DEFERRED` would expire a pair whose every unresolved wait is still well inside the TTL. That is the same disagreement between the pair and its operations that D30 collapses the two parameters to prevent, reintroduced through the clock instead of through the value. The pair's expiry SHALL be the same event as the expiry of the first of its deferred operations to exceed the TTL — one abandoned wait, one incident, one transition — rather than two independent verdicts about the same dependency. That one event SHALL close *every* deferred operation the pair still has unresolved, not only the one that exceeded the TTL: those rows SHALL be marked abandoned rather than silently removed, and the pair SHALL leave `DEFERRED` with none outstanding. Leaving the younger ones recorded would break the coupling this requirement exists to keep — resumption acts on a pair in `DEFERRED`, so a row still claiming a live wait against a pair now in `ERROR` is one nothing will ever honor, and pair state and deferred operations would once more describe the same wait in two independent ways. A younger wait loses nothing by being closed here: while the pair sits in `ERROR` nothing would have acted on it anyway, and if the D69 automatic retry brings the pair back to a working state, its dependencies are recorded afresh from there. Marking the rows belongs to `links-attachments`, which owns the table; raising the incident for an abandoned wait belongs to `operator-console`.

The expiry sweep's interval SHALL be declared next to the TTL in the same section. It is a schedule, not a second TTL: it bounds how late an expiry is noticed, never how long a wait is allowed to last. Scheduling the sweep for a flow SHALL happen wherever a flow's other jobs are scheduled — this capability supplies the job kind, its handler and the interval, and SHALL NOT schedule flows on its own initiative.

#### Scenario: TTL elapses while still deferred
- **WHEN** a pair remains in `DEFERRED` past its configured TTL without the awaited dependency having appeared
- **THEN** the pair SHALL transition to `ERROR`, whichever state it was deferred from

#### Scenario: The same TTL bounds the deferred operation
- **WHEN** a flow declares its deferred-work TTL
- **THEN** that one value SHALL bound both the `DEFERRED` pair and its `pending_operation` rows, and the pair's expiry to `ERROR` SHALL be the platform's signal that the wait was abandoned

#### Scenario: Expiry closes every wait the pair still has
- **WHEN** a pair with two unresolved deferred operations expires on the older one
- **THEN** the transition to `ERROR` SHALL close both — the younger one marked abandoned rather than left recorded against a pair that is no longer `DEFERRED` — and a later resolution of that younger dependency SHALL NOT be expected to move the pair

#### Scenario: The clock follows the oldest unresolved dependency, not the entry into DEFERRED
- **WHEN** a pair entered `DEFERRED` on one dependency, a second dependency was recorded for it later, and the first one then resolves while the second is still unresolved and well inside the flow's TTL
- **THEN** the pair SHALL stay in `DEFERRED` and its expiry SHALL be reckoned from the second dependency's own wait, and it SHALL NOT expire to `ERROR` on a clock started when it entered `DEFERRED`

### Requirement: Both sides deleted moves the pair to DELETED
A `SYNCED` pair whose entity is deleted (or confirmed deleted) on both sides SHALL transition to `DELETED` (D12).

#### Scenario: Both sides deleted
- **WHEN** a `SYNCED` pair's entity is found deleted on both the own-system side and the external side
- **THEN** the pair SHALL transition to `DELETED`

### Requirement: ERROR and NEEDS_ATTENTION recover back to SYNCED
An `ERROR` pair SHALL return to `SYNCED` once its root cause is fixed and an automatic retry succeeds. A `NEEDS_ATTENTION` pair SHALL return to `SYNCED` once an operator records a resolution for it (D12).

#### Scenario: Root cause fixed and retried automatically
- **WHEN** the condition that put a pair into `ERROR` is fixed and the platform's automatic retry mechanism reprocesses the pair successfully
- **THEN** the pair SHALL transition to `SYNCED`

#### Scenario: Operator records a resolution
- **WHEN** an operator submits a resolution for a pair in `NEEDS_ATTENTION`
- **THEN** the pair SHALL transition to `SYNCED`

### Requirement: Restoration from DELETED depends on a restore flag
A `DELETED` pair whose entity reappears SHALL transition to `SYNCED` or to `NEEDS_ATTENTION`, depending on a restoration flag. The flag itself and the mechanics of entity restoration belong to the `deletions` capability; this capability only defines the two possible outcomes of the transition out of `DELETED` (D12).

#### Scenario: Restoration enabled
- **WHEN** a `DELETED` pair's entity is restored and the restoration flag (owned by `deletions`) is enabled for the flow
- **THEN** the pair SHALL transition to `SYNCED`

#### Scenario: Restoration disabled
- **WHEN** a `DELETED` pair's entity is restored and the restoration flag (owned by `deletions`) is disabled for the flow
- **THEN** the pair SHALL transition to `NEEDS_ATTENTION` instead of `SYNCED`

### Requirement: A transition outside the defined set is rejected, not silently ignored
The set of transitions this capability defines SHALL be closed. An attempt to move a pair along a (current state, target state) pair that is not defined SHALL be rejected: the attempt SHALL raise, no `entity_pair` row SHALL be written, and the pair SHALL remain in the state it was in. A rejected transition SHALL NOT be reported to the caller as a successful no-op, and SHALL NOT be recorded as an incident against the record being synchronized — it is a defect in the calling capability, not a condition of that record's data (D12).

`SKIPPED` and `DEFERRED` SHALL additionally be closed to the general transition entry point in both directions — as targets, because entering them records more than the state column (the configuration version a pair was suppressed under; the state a deferred pair returns to, and the operation that put it there), and `DEFERRED` also as a *source*, because leaving it settles the operations behind the pair as well as the pair. D12 defines `DEFERRED → SYNCED`, so a general entry point would accept it: it would clear the pair's return state, mark as synchronized a pair deferred out of `PENDING` that was therefore never created, and leave its unresolved operations open to block the next deferral. Entering and leaving those two states SHALL happen only through the entry points that own that extra state, and an attempt to route around them SHALL be refused with the entry point to use instead.

Where this bites concretely is `DELETED`, which D12 and diagram 4 make reachable from `SYNCED` alone: a pair sitting in `NEEDS_ATTENTION`, `ERROR` or `DEFERRED` whose record is then deleted on both sides has no path to `DELETED`. A capability that needs one — `deletions` above all — SHALL either bring the pair back to `SYNCED` first or raise an extension of D12, and SHALL NOT route around the state machine by writing `entity_pair.state` directly.

#### Scenario: Both sides deleted while the pair is in NEEDS_ATTENTION
- **WHEN** a pair in `NEEDS_ATTENTION` is found deleted on both sides and a `NEEDS_ATTENTION → DELETED` transition is attempted
- **THEN** the attempt SHALL be rejected, the pair SHALL remain in `NEEDS_ATTENTION`, and no row SHALL be written

#### Scenario: A deferred pair is moved by the general transition entry point
- **WHEN** a pair in `DEFERRED` is passed to the general transition entry point with a target D12 allows from `DEFERRED`
- **THEN** the attempt SHALL be refused and name the resumption or expiry entry point instead, and the pair SHALL remain `DEFERRED` with its operations untouched

#### Scenario: A rejected transition is not a silent no-op
- **WHEN** any transition this capability does not define is attempted
- **THEN** the caller SHALL observe the rejection rather than a success, so a missing transition surfaces as a defect while it is being written rather than as a pair that quietly never moved

### Requirement: entity_pair is mutated only from inside the owning flow's locked job
Every mutation of an `entity_pair` row, state transitions included, SHALL happen inside a `FlowJobHandler` invocation for the flow that owns the row — the invocation the scheduler runs while holding that flow's advisory lock (D34) — and SHALL touch only that flow's rows. Exclusivity is per flow, not per row: a handler holding one flow's lock is by construction the only writer of that flow's pairs across all nodes, so no row-level locking is required and no second locking scheme SHALL be added.

Every such write SHALL travel the `DSLContext` the handler was handed — the connection that holds the lock — and no component SHALL write `entity_pair` over a connection it obtained for itself. This includes `canon-model`'s `EntityPairSnapshotRepository`: it SHALL be constructed with the handler's context inside the job rather than bound to a context of its own. That costs no rework of an already-archived capability — the repository takes its `DSLContext` as a constructor argument and is not a shared bean — and it keeps the snapshot and the state transition inside one unit of work, so a handler that fails midway cannot leave a snapshot written and its transition rolled back.

The state-transition entry point SHALL therefore take the caller's `DSLContext`, offer no overload that omits it, and open no connection of its own.

This capability SHALL register the `POLL_MERGE_TICK` handler that holds the lock for the poll/merge job, discharging the confirmation `orchestration` deferred for that job kind.

#### Scenario: Two nodes run the same flow's poll/merge tick concurrently
- **WHEN** two nodes execute the same flow's `POLL_MERGE_TICK` at the same time
- **THEN** exactly one SHALL proceed, the other SHALL defer cleanly without error, and no `entity_pair` row SHALL be written by the deferring node

#### Scenario: A handler writes only its own flow's rows
- **WHEN** a `FlowJobHandler` runs for one flow and processes pairs whose dependencies live in another flow
- **THEN** it SHALL write only `entity_pair` rows of the flow it holds the lock for, and SHALL record work for the other flow (a `pending_operation` for that flow) rather than writing that flow's pairs itself

#### Scenario: A pair's snapshot is persisted during a job
- **WHEN** a handler persists a pair's canonical snapshot while processing its flow
- **THEN** it SHALL do so through the `DSLContext` it was handed, and SHALL NOT use a repository bound to any other connection or data source

#### Scenario: A transition is attempted outside a job's context
- **WHEN** code attempts a state transition
- **THEN** the entry point SHALL require the caller's `DSLContext` — it SHALL offer no overload that omits it and SHALL open no connection of its own
