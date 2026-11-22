## 1. Connector contract: revision methods (delta on `connector-contract`)

- [x] 1.1 Add `listRevisions(String id, Optional<String> sinceRevision)` and `getAtRevision(String id, String revision)` to `Connector`, returning a `RevisionRef` list (revision id, change timestamp) and an `ExternalEntity` respectively; document them as the only capability-gated methods on the surface (D83)
- [x] 1.2 Default both methods to throwing `UnsupportedOperationException` on the interface, so a connector declaring `supportsRevisions=false` implements nothing (`RevisionCapabilityGateTest`). The call-site half — gating on `capabilities().supportsRevisions()` — has no subject yet: the core calls neither method until §6, and lands there
- [x] 1.3 Satisfied by construction, once verified rather than assumed: `ExternalApiGuard` is what a *connector* wraps its own HTTP client in, not something the core wraps connector calls in, so a revision call issued through the connector's existing client is already throttled, backed off and breaker-observed like every other call it makes (D19). `RestStubConnector` demonstrates it — both methods go through the same `send`/`guard.call` path as `get` and `update`
- [x] 1.4 Extend the reusable contract-test suite with a revision block that runs only for connectors declaring `supportsRevisions=true`: chronological oldest-first order, identifiers stable across two `listRevisions` calls and never parsed for ordering, `sinceRevision` honoured *or* full history returned (both conforming), `getAtRevision` returning full native state in `get`'s shape, and a pruned revision raising a non-transient error rather than substituting state
- [x] 1.5 A connector declaring `supportsRevisions=false` implements neither method and is not driven through them: the suite's revision block is skipped for it (`PutOnlyRestStubConnectorContractTest`), and the inherited defaults refuse loudly rather than answering emptily
- [x] 1.5a Contract test: `listRevisions` called with a `sinceRevision` the external system does not hold raises a non-transient error naming entity and revision — never full history, the newest revisions, or an empty list
- [x] 1.6 Document the two methods and the native-payload rule for revision metadata in [docs/connector-authoring.md](docs/connector-authoring.md) — a connector author must know that author/change-date go into the revision's native payload unresolved (D85, D104)

## 2. Load progress schema and resumable task

- [x] 2.1 Flyway migration for `load_progress`: cursor position keyed `(flow_id, entity_type, scope)`, with `scope` carrying a single default value until `multi-scope` makes scopes configurable (D36, D78)
- [x] 2.2 Implement the initial-load batch as a `FlowJobHandler` registered for `FlowJobKind.INITIAL_LOAD`, doing every `entity_pair` and `load_progress` write through the `DSLContext` the handler is handed — that connection holds the flow's advisory lock for the batch's duration (D34); a write over any other connection is outside the lock (discharges `orchestration` §3.1 for this job kind)
- [x] 2.3 The job kind recurs on its own row (`RecurringTaskWithPersistentSchedule`), so "self-rescheduling" is the substrate's, not a mechanism of this capability's: each tick processes one batch, commits, and releases the lock. Registered in `InitialLoadFlowJobs` and wired in `InitialLoadConfiguration`, **unscheduled** — flow activation is nobody's, exactly as for `POLL_MERGE_TICK` and `DEFERRED_TTL_EXPIRY`; do not invent an activation path here
- [x] 2.4 Bound each batch by record count and elapsed time so a continuously running load cannot starve the flow's other job kinds of the lock
- [x] 2.5 Integration test: a batch that dies mid-page keeps the pages it had committed and resumes from them (`InitialLoadBatchTest`), and a fresh handler instance resumes from the row alone — the load carries no state in the process
- [x] 2.6 Test: a bounded batch releases the flow's lock while the load is still unfinished, and another job takes it immediately; a second node attempting the same flow's batch defers instead of interleaving (`InitialLoadFlowJobsTest`)
- [x] 2.7 Enumerate the source side through `listChanged(scope, since, cursor?)` with `since` at the beginning of time, persisting the returned cursor as the `load_progress` position; do not enumerate via `listIds` plus a `get` per record

## 3. Matching rules and match-only mode

- [x] 3.1 Define the `initialLoad` section at `SectionLevel.ENTITY_TYPE` — match keys plus the match-only flag (D20) — ship its JSON Schema next to the code that reads it, and register the descriptor with `flow-config`'s `SectionSchemaRegistry`
- [x] 3.2 Supply a `SectionCheck` that compiles every declared match-key expression at save time, reporting a failure as a violation of this section (the rule JSON Schema cannot express, same treatment as `mapping-config`'s expressions, D11)
- [x] 3.3 Implement matching: evaluate each declared key on both sides, treat a key that evaluates to nothing as "no candidate" rather than as a value that matches other absent keys, and fall back to `entity_pair`-recorded ids alone when no key is declared (`LoadMatcher`)
- [x] 3.4 Implement match-only: a matched record pairs via `EntityPairRepository.createPending`; an unmatched record creates nothing (D20)
- [x] 3.5 Test: match-only flow with one matching and one unmatched source record produces exactly one `PENDING` pair and zero connector `create` calls
- [x] 3.6 Test: a record whose match key evaluates to nothing does not pair with another record whose key is also absent
- [x] 3.7 Build the counterpart-side key index: `load_match_index`, keyed `(flow_id, entity_type, side, key_ordinal, key_value, external_id)` — the ordinal because two alternative keys can produce one string, the record because two records carrying one value *is* the ambiguity §7.7 reports. Filled by a cursor-tracked enumeration pass of the same job, dropped for that entity type once its load drains. `load_progress` gained `side` (V8) so the two passes do not share a cursor
- [x] 3.8 The index pass runs before the source side is read and is skipped entirely for an entity type with no declared key. *Looking a source record up* in the index lands with §6, where there is a pair to create from the answer
- [x] 3.9 Supply this section's `MappedFieldExtractor`: a match key declared as a native field name is contributed to the save-time mapped-field check (D11); a key declared as an expression contributes nothing and that limit is documented with the section
- [x] 3.10 Resumption of an interrupted index pass is covered (`MatchIndexPassTest.anInterruptedIndexPassResumesFromItsOwnCursor`), as is an index a batch left behind after its last commit
- [x] 3.11 Document the section (keys, match-only, worked example) in [docs/flow-configuration.md](docs/flow-configuration.md)'s section catalogue and propose the matching decision for `docs/sync-platform-requirements-v2.0.md` §7.7, which presupposes but never states it

## 4. Ambiguous-match handling

- [x] 4.1 Detect more than one candidate for a source record during matching
- [x] 4.2 Raise a `MATCH_AMBIGUOUS` incident (D70) carried on the batch's outcome and logged — no `sync_incident` write, no incident store of this capability's own, until `operator-console` lands
- [x] 4.3 The matcher returns normally on an ambiguity rather than failing the batch, and the page's cursor is committed after the page as it is for any other page (`InitialLoadBatchTest`), so the record is behind the cursor and the load goes on
- [x] 4.4 Test: a source record with two plausible candidates produces the incident and no `entity_pair` (`LoadMatcherTest`)

## 5. Incremental sync is not gated on the load

- [x] 5.1 Verified by inspection, and structurally: no code reads `load_progress` outside this capability's own batch, and the scheduler's row-per-job model has no way to express "gated on another job" — a flow's poll tick is scheduled and claimed exactly as it is for a flow with no load at all
- [x] 5.2 Test: with a load mid-cursor, another job takes the flow's lock as soon as the batch in flight releases it, and a second node's batch defers rather than interleaving (`InitialLoadFlowJobsTest`)

## 6. Per-revision creation

- [x] 6.1 Branch entity creation on `capabilities().supportsRevisions()`: per-revision replay when true, current-state-only create when false or absent (D88)
- [x] 6.2 Implement ordered replay: `create` from the first revision, then one `update` per subsequent revision in chronological order, never a direct create at the latest state (D84, F17)
- [x] 6.3 Reuse the same path when steady-state incremental sync discovers a new, previously-unpaired entity (F17) — **transferred to `change-detection` §8.1c**, which owns the caller. Nothing to build here: `CounterpartCreator` and `LoadMatcher` are the path, and the poll cycle that would call them does not exist; carried in `AGENTS.md`
- [x] 6.4 Keep the pair in `PENDING` for the whole replay and resolve it to `SYNCED` only after the last revision, through `PairLifecycle` (`LoadMatcherTest`); no state of this capability's own
- [x] 6.5 Apply the flow's directional skip decision at the moment of creation, on the same terms as any other creation (`SkipGate`, D106) — a suppressed creation goes to `SKIPPED` without any revision being written
- [x] 6.6 Unit test: an entity with N revisions produces exactly 1 create + (N-1) updates in chronological order, and never a create at the latest state
- [x] 6.7 Build the create draft from the canonical entity through the flow's `write` expressions (`EntityDraft`, whole-entity create per `connector-contract`), excluding `readOnly` fields, and the per-revision updates through the ordinary patch path (`CanonPatchComputer`, D99, D104)
- [x] 6.8 Commit the `entity_pair` row in `PENDING` with the source side only **before** calling `create`, and write the returned counterpart id onto that row afterwards (`LoadMatcher`, and `entity-pair-lifecycle`'s new `recordCounterpart` — the delta spec for it ships in this change, since nothing may write those columns around that capability)
- [x] 6.9 Treat a `PENDING` pair with a null counterpart side as "creation may already have happened": report it and never issue a second `create`. Reconciling *which* entity the interrupted create produced is not implementable against this contract — `get` addresses one record by id and the enumerations run before the entity existed — so it is an operator's, under a new classifier `CREATE_UNCONFIRMED`, added to `operator-console`'s own change rather than carried as a delta here — a delta would put D70's enum into `openspec/specs/` while `sync_incident` does not exist
- [x] 6.10 Test: a pair reserved but never confirmed produces exactly one `CREATE_UNCONFIRMED` incident and no second `create`, and a pair parked in `SKIPPED` is not mistaken for one (`LoadMatcherTest`)
- [x] 6.11 Defer a pair whose link names an entity not yet loaded (F11) — implemented in §12 rather than deferred to `links-attachments`, together with the link resolution and the `pending_operation` table it takes
- [x] 6.12 Test: a child read before its parent is linked to the parent's counterpart once the entity type drains, and a link into an entity type still loading defers, resumes and is attached within the same load (`LinkPhaseTest`)

## 7. Revision metadata mapping

- [x] 7.1 Confirm by test — not by new core code — that a `read` expression over a revision's native payload populates a target field from that revision's own author/change date, since metadata arrives as native payload (D85); no binding is added to `ResolutionContext` or `MappingExpression`
- [x] 7.2 Test: a revision whose payload carries no author yields "nothing" (not a JSON null) for the mapped field (D10)

## 8. Revision-transfer progress

- [x] 8.1 Flyway migration for `revision_replay_progress`: `(flow_id, entity_type, external_id)` primary key with `last_applied_revision`, plus `creation_complete` — without it, finding the replays an interruption left half-done costs one `listRevisions` per pair, against the external system, on every batch (D86)
- [x] 8.2 Persist `last_applied_revision` after each successfully applied revision, in the same unit of work as the write it records, not only at the end of the replay
- [x] 8.3 Keep the record after creation completes — `revision-replay-steady-state` reuses it (D109, D112); document that it is never reset
- [x] 8.4 On resume, request history with `sinceRevision = last_applied_revision` and tolerate a connector that returns full history anyway, truncating core-side
- [x] 8.5 Fail the creation attempt (`PENDING → ERROR`, cause recorded) when the source no longer holds `last_applied_revision` — never restart from the first revision, never jump to latest (`LoadReplayResumer`)
- [x] 8.6 Integration test: restart mid-replay resumes from `last_applied_revision` without reapplying applied revisions; a pruned `last_applied_revision` moves the pair to `ERROR` (`ReplayResumeTest`). The resume pass runs first in every batch, because the record that says a replay is unfinished is one matching never looks at again

## 9. Handoff to three-way comparison

- [x] 9.1 Build the pair's snapshot from the last applied revision's state only, once replay completes — the creator hands the applied state back with the created id (`CreatedCounterpart`), because the record the load read is ahead of it whenever a replay stopped short (D87)
- [x] 9.2 The pair transitions `PENDING → SYNCED` against that snapshot; the comparison itself is `change-detection`'s and does not exist yet, so its end-to-end test lands there
- [x] 9.3 Test: the snapshot holds the applied state and the pair reads back canonized (`LoadMatcherTest`); that state is the last applied revision's by construction, since it is the only one the replay hands back

## 10. Progress reporting
- [x] 10.2 `LoadMetrics` counts `initial_load.writes` per flow and entity type — one per create and one per applied revision — and adds no throttle, pacing or interval adaptation of its own; rate-limit backoff stays the connector's (D19, D61). Wired from a `MeterRegistry` when the deployment has one
- [x] 10.3 Test: an entity with three revisions counts as three writes, one with a single revision as one, and a revision changing nothing this flow maps as none (`LoadProgressReportingTest`)

## 11. Record what this change does not close

- [x] 11.1 `AGENTS.md` records this capability, the deltas it carries (revision methods on `connector-contract`, `findBySideId`/`recordCounterpart` on `entity-pair-lifecycle`, the link half of `links-attachments`, `targetEntityType` on `mapping-config`), and everything it does not close: flow activation, the comparison a created pair is handed to, canonical links in the snapshot, link diffs inside a replay patch, matching as a numbered decision, and the side missing from D78's key. The reserve-before-create rule is now a convention there

## 12. Two-pass link creation (delta on `links-attachments`)

- [x] 12.1 Flyway migration for `pending_operation` — the table `entity-pair-lifecycle`'s `DeferredOperations` was written against and no deployment had (F11, D28) — carrying the flow, so ending a wait is a lookup by `(flow_id, dependency)` and not a scan of one flow's pairs, and separating *resolved* from *abandoned*, which are the two different answers the pair's exit rule turns on (D30)
- [x] 12.2 Implement `PendingOperations` against that table as the deployed `DeferredOperations` (`LinksConfiguration`), taking the caller's `DSLContext` for every write so a pair's state and the rows behind it stay one unit of work (D34); test it against the real rows (`PendingOperationsTest`), including that a wait closed as abandoned is never revived by a late arrival
- [x] 12.3 Flyway migration for `link_attachment`: the links an entity was created without, recorded from the state the load applied and in the same unit of work as the creation — not re-read from the source when the phase runs, which would attach a link the creation never had
- [x] 12.4 Exclude `kind: link` fields from the create draft and from every replay patch (D29): a link written at creation carries the *source* system's id, and two entities linking to each other could not be created at all
- [x] 12.5 Add `targetEntityType` to a link field's declaration (delta on `mapping-config`, schema + `MappedField` + save-time rejection): pair identity is unique per flow, entity type and side, so a target id alone selects no pair. That it names an entity type the flow declares is not checked — a `SectionCheck` sees its own subtree, not the envelope (D11) — and the limit is documented with the field
- [x] 12.6 Implement `LinkResolver`: a link target on the side it was read from becomes the id the counterpart carries, through `entity_pair` and nothing else (D6). A pair naming no counterpart yet counts as unresolved, exactly as no pair does
- [x] 12.7 Implement the attachment phase as a phase of the batch (D31), running for an entity type once its source side has drained, bounded by the same budget, writing a `cardinality: many` field as D117's added/removed pair and a `one` field as the value it is
- [x] 12.8 Defer the pair on every unloaded target rather than attaching the half that resolved (`PairLifecycle.defer`), and end its waits from the load that creates the awaited record (`LinkBookkeeping.recordLoaded`), applying them through `resumeReadyPairs` under the flow's own lock (D28, D34) — including for a record the load *matched* rather than created, which is equally a record that now has a counterpart
- [x] 12.9 `InitialLoadCompletion`: an entity type is backfilled when its source cursor has drained, nothing is left to attach, and no pair of that type is deferred. Nothing calls it, for the same reason nothing schedules the load — flow activation is owned by no change
- [x] 12.10 Tests: the child-before-parent case, a cycle of mutual links created and linked without either waiting, a deferral resumed and attached within the same load, a wait that never ends leaving its entity type unfinished, and an entity with no links queued for nothing (`LinkPhaseTest`)
