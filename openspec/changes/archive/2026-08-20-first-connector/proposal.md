## Why

Seven capabilities are implemented and archived, and not one line of the platform has ever spoken to a real external system. Everything the core does today is exercised against in-memory fakes and WireMock stubs: `Connector` (D8) has never been implemented against a live API, no connector module exists, `connectors/` is not in `settings.gradle`, and — because flow activation is owned by no change — nothing anywhere calls `FlowJobScheduler.schedule`, so `INITIAL_LOAD`, `POLL_MERGE_TICK` and `DEFERRED_TTL_EXPIRY` ship registered and permanently idle. A deployed service cannot be made to load anything, by any supported means.

This change closes that gap with the smallest end-to-end slice that is still real: one genuine connector — **sferaTasks**, the organization's own task system — wired into the deployable JAR, and the activation path that gets a flow from "a configuration document an analyst wrote" to "a running backfill". It is proven by an end-to-end test that starts the real Spring context, activates a flow whose external side is a stub connector, and watches the backfill create tasks through the real connector and pair them in `entity_pair`.

The own system is the right first connector precisely because of the direction a backfill runs: `InitialLoadBatchHandler` reads `flow.externalSide()` and creates on `flow.ownSide()` (D36, §7.7). The sferaTasks connector is therefore the one on the *writing* end of the first load — it is what `create` and the match-index pass actually drive — and a stub on the external side is enough to feed it. The reverse pairing would exercise no write path at all.

## What Changes

- Add `connectors/sfera-tasks/`, the first connector module, implementing the whole D8 surface against the sferaTasks REST API, and include it in the root `settings.gradle` — the first use of the module group `connectors/README.md` describes. `core/` does not change to accommodate it (D6, F2).
- Require that connector to pass `ConnectorContractTestSuite` unmodified — the D99/D104/D117/D90 prohibitions become a build failure for it, as they will for every connector after it.
- Require the connector to hold its own credentials — a Bearer token read from the deployment's environment, never from flow configuration and never through the core (N10, D90, D91): a side declaration names a connector and nothing it authenticates with.
- Record what sferaTasks does *not* offer as declared, loud limitations rather than silent no-ops: it has no delete and no attachments API, so those five contract methods fail explicitly (F9, §12), and it keeps no per-entity revision history, so the connector declares `supportsRevisions(false)` and inherits the two throwing defaults (D83).
- Wire connector beans into the deployed service so that the name a flow's side declares (`sides.A.connector`) resolves to the serving `Connector` bean — the map `Connectors.byName` already expects — and require a deployment that serves no connector by a declared name to fail loudly rather than load nothing.
- Introduce **flow activation** as a capability with a named owner: creating a flow row, saving its configuration document through the validating save path, and scheduling that flow's jobs through `FlowJobScheduler` — the obligation AGENTS.md records as "owned by no change today". Deactivation (unscheduling) is included, because an activation path that cannot be reversed is one nobody can safely point at a real system.
- Require activation to schedule only the job kinds whose handler does work today — `INITIAL_LOAD` and `DEFERRED_TTL_EXPIRY` — and to leave `POLL_MERGE_TICK` unscheduled until `change-detection` gives it a body: a tick that takes the flow's advisory lock to do nothing competes with the backfill for that lock (D34).
- Require the deferred-work sweep's interval to come from the configuration section that already declares it (`deferredWork.sweepInterval`, `DeferredWorkSettings`) rather than from an interval invented at the activation site — the second half of the same AGENTS.md obligation.
- Add the end-to-end test that ties all of the above together: real Spring context over Testcontainers Postgres, a flow whose external side is `core`'s existing `InMemoryConnector` test fixture registered as a bean and whose own side is the sferaTasks connector pointed at WireMock, activated through the activation path, ending with tasks created in sferaTasks and `entity_pair` rows in `SYNCED` carrying their first snapshot (D87).

Explicitly **not** in this change, and each for a reason:

- Steady-state polling. `POLL_MERGE_TICK`'s body belongs to `change-detection`; the backfill is the only job kind with a body today.
- An operator-facing HTTP or CLI surface (N8). Activation here is a programmatic entry point plus its wiring; the surface that calls it from outside the process is `operator-console`'s.
- A production stub-connector module. The external side of the first load is a test bean, not a deployable integration — `core`'s `InMemoryConnector` fixture is already a complete `Connector` and is what the end-to-end test registers.
- Revision replay (D83, D84). sferaTasks keeps no history, so the load's per-revision path is not reachable from this flow at all.
- Runtime configuration reload (F12, D81). Activation writes a schedule row, which takes effect without a restart; a *configuration edit* still requires one, exactly as `flow-config` states.

## Capabilities

### New Capabilities
- `flow-activation`: how a configured flow starts and stops doing work — the flow row and its lock key, the validated configuration document, the scheduling of that flow's jobs at intervals read from configuration, and the refusal to activate a flow whose configuration names a connector the deployment does not serve (F1, F12, D33, D34, D120).
- `sfera-tasks-connector`: the first real implementation of the connector contract (D8) — sferaTasks as a flow side: its credential handling (N10, D90, D91), its pagination and `updated_at` ordering guarantees (D119), its patch-based write path (D99, D104), and the declared limitations where its API offers nothing to implement against (F9, §12).

### Modified Capabilities
- `connector-contract`: two deltas, both surfaced by the first connector that lives outside `core`'s own package and the first whose external system cannot delete.
  - **Deletion becomes a declared capability** (`supportsDeletion`, F9/§12). The compliance suite requires `delete` to be idempotent (D4), and sferaTasks has no deletion endpoint at all — leaving a connector two choices, both wrong: report a deletion that did not happen, or fail a suite it conforms to. The flag is the one that defaults to *served*, because `delete` is a required method of the surface rather than an optional extra like revision history, and a `false` default would silently exempt every existing connector from D4. `ConnectorLimitations` derives the §12 paragraph from it, so the suite additionally requires the shortfall to be documented.
  - **The suite's nested types become public.** As `protected`, `ConnectorUnderTest` and `WriteRequest` could only be constructed from inside `org.tasksyncronizer.core.connector` — so the usage the suite's own javadoc documents (extending it from a `connectors:*` module) had never compiled. A defect, found the first time anyone did what the docs say.

## Impact

- **New module** `connectors/sfera-tasks/` (added to `settings.gradle`; depends on `core`, and on `testFixtures(project(':core'))` for the contract suite). First entry in a directory that is currently a README.
- **`core/`**: a new `activation` package holding the flow-activation entry point. `initial-load`, `flow-config` and `entity-pair-lifecycle` are consumed exactly as they stand (`FlowRepository.create`, `FlowConfigService.save`, `FlowJobScheduler.schedule`, `DeferredWorkSettings.sweepInterval`). `connector-contract` gains one capability flag and two visibility fixes — see Modified Capabilities.
- **`app/`**: connector bean wiring (the map `InitialLoadConfiguration` already assembles by bean name), a `FlowActivationConfiguration`, and the end-to-end test — which needs `testFixtures(project(':core'))` on the app test classpath.
- **Dependencies**: WireMock and Testcontainers are already in the version catalog; an HTTP client for the connector is added there if one is needed (never pinned in a module's `build.gradle`).
- **Secrets**: the first place in the repository where a real credential is read at runtime — by the connector module, from the environment. CI and the end-to-end test run against WireMock with a fake token, so no credential enters code, commits, or the core (D90, D91).
- **Depends on**: `project-bootstrap`, `orchestration`, `connector-contract`, `flow-config`, `mapping-config`, `entity-pair-lifecycle`, `initial-load` — all archived and implemented. Nothing here is blocked on an unimplemented capability.
- **Discharges** two obligations recorded in AGENTS.md: "Scheduling a flow's jobs — flow activation" and "Scheduling the first initial-load batch".
- **Leaves open**: `mapping-config`'s save-time D11 check still runs against a cold `SchemaCache` at startup (`connector-contract`'s obligation), and incidents raised by the load are still only logged until `operator-console` lands. Neither blocks this slice. Two more are carried out of this change and recorded in AGENTS.md: nothing in the core reads `supportsDeletion` yet (whichever change owns `deletions`/D14 owes consulting it), and the sferaTasks wire format was written against this change's own design summary rather than against responses recorded from a live system — so the connector is proven against the format, not against the system.
