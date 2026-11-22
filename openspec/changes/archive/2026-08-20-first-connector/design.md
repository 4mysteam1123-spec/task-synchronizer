## Context

See [proposal.md](./proposal.md) — Why. What shapes the approach technically:

- **The backfill's direction is fixed.** `InitialLoadBatchHandler` reads `flow.externalSide()` and creates on `flow.ownSide()`. sferaTasks is the own side, so it is on the writing end; the external side is a stub. When the flow declares match keys, the own side is *also* read (the match-index pass), which is what makes the real connector's read path reachable from the end-to-end test.
- **Everything the load needs already exists and is archived.** `FlowRepository.create`, `FlowConfigService.save`, `FlowJobScheduler.schedule/unschedule`, `DeferredWorkSettings.from`, `Connectors.of(Map<String, Connector>)` keyed by Spring bean name. This change writes no new core mechanism except the entry point that calls them in order.
- **`core` is Spring-free** (jOOQ, Jackson, db-scheduler, Resilience4j). The activation entry point lives in `core` and is wired in `app`, like every other capability.
- **No schema change.** No new table, no new Flyway migration, no jOOQ regeneration.
- **sferaTasks, as reported by its owners:** REST/JSON, bearer token; task list, task by id, create (POST returning the created task), partial update (PATCH); Spring-style `page`/`size` pagination; a change timestamp that the list can be filtered and sorted by, with an id tiebreak available; no deletion, no attachments, no revision history.

## Goals / Non-Goals

**Goals:**

- One connector module whose only knowledge of the platform is `Connector` and the shapes in `core/.../connector/` — no Spring, no jOOQ, no scheduler.
- An activation entry point small enough that the next capability that needs one (`operator-console`) puts an HTTP surface *in front of* it rather than around it.
- An end-to-end test that fails when any link in the chain breaks — wiring, validation, scheduling, locking, paging, matching, creation, snapshotting.

**Non-Goals:**

- Deciding what an operator-facing API looks like (N8). The entry point takes a flow id and a document; how a person supplies them is `operator-console`'s.
- A general "connector SDK". The second connector is what will show which parts of the first one were reusable; extracting them earlier would be guesswork.
- Making the stub connector deployable. It is a test bean.

## Decisions

### D-A1: Activation is one core class with two methods, not a scheduler-aware service

`FlowActivation.activate(UUID flowId, JsonNode document)` and `deactivate(UUID flowId)`, in `core/.../activation/`, over the existing repositories, `FlowConfigService` and `FlowJobScheduler`.

*Alternative — put activation in `app` as Spring wiring:* rejected. The ordering below is a correctness property, not assembly detail, and it needs its own tests; an `app`-only class is testable only through a Spring context.

*Alternative — extend `FlowConfigService.save` to also schedule:* rejected. Saving configuration and scheduling work are separately meaningful (an operator edits a document of a flow that is deliberately unscheduled), and the save path is deliberately narrow.

### D-A2: Ordering — validate, then create, then save, then schedule

1. Resolve both sides' connector names against `Connectors` and fail if either is unserved.
2. Create the flow row if it does not exist (`FlowRepository.create`, which lets the column's sequence assign the lock key — D120).
3. Save the document through `FlowConfigService.save(flowId, document, expectedVersion)`, where `expectedVersion` is the flow's current `config_version` (0 for a flow that has never been configured); a `Rejected`, `VersionConflict` or `UnknownFlow` result aborts activation.
4. Only then schedule the jobs.

Scheduling last is the only ordering whose partial failure is harmless: a crash between (3) and (4) leaves a configured, unscheduled flow — which is precisely the state re-activation repairs, and which does no work in the meantime. The reverse order can schedule a flow whose configuration was then rejected, and the batch handler treats "no document" as "nothing to load" and logs at debug — a flow that looks activated and quietly does nothing forever.

Activation is deliberately **not** one transaction: `FlowJobScheduler` writes through its own connection, and wrapping a db-scheduler write in a caller's transaction is how you get a schedule row nobody can see. The idempotence in D-A3 is what covers the gap instead.

### D-A3: Activation is idempotent, and re-activation is the repair path

`schedule` is already "insert or reschedule" (`WHEN_EXISTS_RESCHEDULE`), so one row per `(flow, kind)` holds regardless of how many times activation runs. `create` is skipped when the flow row exists. The document is saved at the version it was read at, so two concurrent activations are ordered by the same compare-and-set two concurrent editors are.

This is what makes "run activation again" a legitimate answer to any partial failure, including one caused by a crash — and why deactivation exists here rather than in a later change: without it, an activation aimed at the wrong flow could only be undone by hand-editing `scheduled_tasks`.

### D-A4: Activation schedules `INITIAL_LOAD` and `DEFERRED_TTL_EXPIRY`, and nothing else

`POLL_MERGE_TICK`'s handler is a registered skeleton owning no polling logic (`change-detection`'s). Scheduling it would take the flow's advisory lock on every tick to do nothing, in direct competition with the backfill that needs it (D34). `REVISION_REPLAY` and `CROSS_FLOW_RECOMPUTE` have no handler at all, and `FlowJobScheduler` refuses a kind it has no handler for.

The set is expressed as a constant in `FlowActivation` with the reason next to it, so the change that gives poll/merge a body adds one line here and a test that catches the omission.

### D-A5: Intervals — sweep from the flow's document, batch cadence from a deployment property

`DeferredWorkSettings.from(document).sweepInterval()` for the sweep: the section already exists, is validated and defaulted, and AGENTS.md records that whoever lands activation owes reading it rather than picking an interval of its own.

The initial load has no such section, and this change does not add one: how often a backfill takes the flow's lock is a deployment throughput knob, not analyst-facing configuration, and inventing a per-flow field would be `initial-load`'s section to extend. It comes from a Spring property passed into `FlowActivation` at construction, so the core class still receives a value rather than choosing one.

*Implemented as* `tasksyncronizer.activation.initial-load-interval` (default `PT1M`), bound through an `ActivationProperties` record — the namespace the deployment's other node-level settings already use (`tasksyncronizer.orchestration.*`), rather than the bare `activation.` this section first wrote, so `docs/deployment.md` documents one prefix and not two.

### D-A6: Activation takes no flow advisory lock, and a test guards that

It mutates no `entity_pair` row, and the lock is held for a job's whole duration — an activation that took it would queue behind that flow's running batch, which for a backfill can mean minutes. This mirrors the exception the save path already carries and is guarded the same way (a test in the shape of `SavePathTakesNoFlowLockTest`), because "make it consistent with the locking rule" is exactly the well-meant change that would break it.

### D-C1: `connectors/sfera-tasks`, Spring-free, on the JDK's own HTTP client

Module `connectors/sfera-tasks`, package `org.tasksyncronizer.connectors.sferatasks`, depending on `core` and `testFixtures(project(':core'))`. Transport is `java.net.http.HttpClient` with Jackson — both already available, no new dependency, and nothing pulls Spring into a connector.

*Alternative — Spring's `RestClient`:* rejected. It would make every future connector a Spring module for no gain; the contract is a plain interface and the wiring lives in `app`.

### D-C2: The bean name **is** the connector's name in flow configuration

`InitialLoadConfiguration` builds `Connectors.of(Map<String, Connector> byBeanName)`, so a side declaring `"sferaTasks"` resolves to the bean named `sferaTasks`. The module contributes an `@Configuration` that `app` imports (or `app` declares the bean — decided at implementation, the observable contract is the name). D-A2's first step turns a name that resolves to nothing into an activation failure instead of a recurring job error.

### D-C3: Credentials from the environment, at the connector's own boundary

Base URL and bearer token come from the deployment environment (`SFERA_TASKS_BASE_URL`, `SFERA_TASKS_TOKEN`), read in the module. The core never sees them, the flow document has nowhere to put them (the envelope's `side` is `additionalProperties: false`), and outbound values are checked with `SecretFieldGuard` so a credential cannot ride out in a payload. The end-to-end test points the base URL at WireMock with a fake token.

### D-C4: Keyset paging on `(updateDate, id)`, with the page number never leaving the request

The cursor is an opaque token carrying exactly the last record read: `{updateDate, id}`. To serve the next page the connector queries `updateDate >= <updateDate>` sorted by `updateDate,asc` then `id,asc`, walks the API's `page` parameter from zero, discards every record at or before `(updateDate, id)`, and returns the first page's worth of what is left. No page index is ever stored in the cursor.

sferaTasks' filter accepts simple per-field conditions only — no `AND`/`OR`, and no comparison on `id` — so the exact keyset predicate `updateDate > T OR (updateDate = T AND id > lastId)` cannot be pushed down. The inclusive `>=` anchor plus a client-side discard is its equivalent, at the cost of re-fetching the records that share the anchor's timestamp.

*Alternative — carry the page number in the cursor:* rejected, and this is the subtle one. Under a page-number cursor, a task updated during the load moves to the end of the ordering, every task after it shifts one position toward the front, and the next page starts one record too late — a **skipped** record, which D119 names as the failure that matters (a duplicate is harmless under D4). A cursor that names a value rather than an offset is immune: a record leaving the middle of the ordering does not move the anchor.

*Alternative — keep a page hint alongside the anchor, to skip re-fetching the discarded prefix:* rejected. The hint is an offset again, and it is wrong in exactly the case it exists for — a tie group large enough to span pages, whose members can shift while it is being walked. `updateDate` carries millisecond precision, so a tie group is normally a handful of records inside one page; paying one re-fetched page for a correctness property is the right trade.

Resumption gets the same property for free: the cursor `load_progress` committed is a value, so the batch after a restart re-reads at most the anchor's own timestamp group and skips nothing — which is why the anchor has to be inclusive. A strict `>` anchor would drop every record sharing the anchor's millisecond that had not been read yet, silently.

### D-C5: Partial update, and no read before a write

sferaTasks serves PATCH, so the connector declares `PartialUpdateSupport.supported()` and extends `PartialUpdateApplier`. `ReadModifyWriteUpdater` and its unguarded-write-race limitation (D108) do not apply here — worth saying out loud, because the first connector is what the second one copies.

### D-C6: What sferaTasks does not offer fails loudly

`delete` and the four attachment methods raise `ConnectorException` naming the limitation — non-transient, so the retry tiers report rather than retry. Not `UnsupportedOperationException`, which the platform's failure handling does not classify; and emphatically not an empty list from `listAttachments`, which reads at the core as "this task has no attachments" and would make a future attachment sync silently believe it had converged.

`supportsRevisions` stays false, so `listRevisions`/`getAtRevision` keep the contract's throwing defaults and the load creates each task in a single write rather than replaying history.

*Amended during implementation, because this decision and the contract suite could not both hold.* The suite's D4 check requires `delete` to succeed quietly on an entity that is already gone, and a system with no deletion endpoint at all cannot be idempotent about deleting. The two honest ways out were both wrong — report a deletion that did not happen, or override a check task 4.1 forbids overriding — so deletion became a declared capability instead (`ConnectorCapabilities.supportsDeletion`, a delta on `connector-contract`; see the proposal). The suite now branches on the declaration exactly as it already branches on `supportsPartialUpdate`, and additionally requires the shortfall to be describable by `ConnectorLimitations`, so a connector cannot opt out of the check without opting into the documentation.

Attachments got no such flag: nothing in the core branches on attachment support yet, and a capability nobody reads goes stale before its first reader arrives. They stay a raise-and-document limitation, which is what F9/§12 asks for.

*Also amended:* the suite's nested `ConnectorUnderTest` and `WriteRequest` were `protected`, which meant no subclass outside `org.tasksyncronizer.core.connector` could construct them — the documented `connectors:*` usage had never compiled. They are public now.

### D-C7: Schema discovery reads sferaTasks' field-metadata endpoint

sferaTasks serves an endpoint describing a task's fields, so `discoverSchema` asks it and returns those native names as sferaTasks currently spells them: a field added there becomes mappable without a redeploy (D9), and the D11 mapped-field check compares against the API's own spelling.

*Alternative — derive the field set from a sampled page of tasks:* rejected now that the endpoint is confirmed. Sampling reports an empty schema for an empty system and silently omits any field no sampled task happens to populate, which is exactly the case D11 exists to catch.

Caching is the core's (`SchemaCache`), so the connector asks the API on every call and holds nothing.

### D-E1: The end-to-end test uses `core`'s `InMemoryConnector` as the external side

`InMemoryConnector` (core test fixtures) is already a complete `Connector` that stores what it is given, pages deterministically, and holds no credentials. The test registers it as a bean under the name the flow's external side declares. No stub module, nothing stub-shaped in the deployable JAR.

### D-E2: Two end-to-end scenarios, because one would leave the read path unexercised

1. **Create-only.** The entity type declares no `matchBy`, so the own side is never read: N stub records in, N tasks created in sferaTasks (asserted at the WireMock boundary), N `entity_pair` rows `SYNCED` with a first snapshot (D87).
2. **Match then create.** The entity type declares `matchBy`, one task already exists in sferaTasks carrying the matching key, and the load pairs that one instead of duplicating it (D20) while creating the rest. This is what drives the real connector's `listChanged` — the match-index pass — and it is the scenario that would catch a paging bug.

*Clarified during implementation:* a **matched** pair is `PENDING`, not `SYNCED`. Nothing was written to either side, so there is no applied state to snapshot and no first snapshot to move the pair on (D87) — only the created pair reaches `SYNCED`. The test asserts both, because "two pairs, one of them synchronized" is the outcome and "two synchronized pairs" would be a different, wrong one.

A third scenario was added for task 8.5 (**deactivate mid-backfill, then resume**), and it needed a seam the fixture did not have: the app's batch budget is 500 records, so a batch drains any fixture a test can reasonably seed before the test thread gets to look, and there is no moment "mid-backfill" to catch. The external side is therefore a thin wrapper over `InMemoryConnector` that stops serving reads from the *n*-th call onward — a test bean, still nothing stub-shaped in the JAR.

Both activate through `FlowActivation` against a real Spring context over Testcontainers Postgres, and wait on the observable outcome with Awaitility rather than sleeping, since the scheduler decides when the batch runs.

## Risks / Trade-offs

- **sferaTasks' real API differs from the summary above** (parameter names, response envelope, id location) → the first implementation task is a WireMock fixture recorded from the real API's actual responses; everything after it is written against that fixture, so a mismatch surfaces on day one rather than in the end-to-end test.
- **A page-number-based reading of D-C4 creeps back in** (it is simpler, and the API's `page` parameter invites it) → the contract suite does not cover mid-load mutation; add a connector-level test that updates a record between pages and asserts nothing is skipped.
- **A tie group larger than one page degrades throughput**: every request under that anchor re-fetches the discarded prefix, so a group spanning *k* pages costs O(k²) fetches to cross. At millisecond precision this needs a bulk write landing hundreds of tasks in the same millisecond; the connector logs when a discarded prefix fills a whole page, so the situation is visible rather than merely slow.
- **The end-to-end test is the first thing in the repo that depends on the scheduler actually firing**, so it can flake on a slow machine → poll for the outcome with a generous ceiling, and give the load a short batch interval in the test profile rather than shortening the wait.
- **`SchemaCache` is cold at startup**, so D11's mapped-field check does not run for a flow at boot — an inherited gap (`connector-contract`'s obligation), not one this change introduces. Activation validates the document it is given, which is the check an operator sees.
- **Incidents are still only logged.** A load that reports `CREATE_UNCONFIRMED` or a failed match key in this slice leaves a log line and nothing queryable, until `operator-console` lands. The end-to-end test asserts on outcomes, not on incidents.
- **A real credential now exists in the deployment's environment.** Nothing in CI or tests uses one; the risk is operational (a token in a shell history or a compose file), and the connector's README says where it is expected to come from.

## Migration Plan

Nothing to migrate: no schema change, no existing behavior replaced. A deployment that never calls activation behaves exactly as it does today — every job kind registered and unscheduled. Rollback is `deactivate(flowId)`, which removes the schedule rows and leaves configuration, progress and pairs intact; the connector module can be dropped from `settings.gradle` without touching `core`.

