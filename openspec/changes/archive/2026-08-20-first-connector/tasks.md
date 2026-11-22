## 1. The connector module exists and builds

- [x] 1.1 Create `connectors/sfera-tasks/` with `build.gradle` (depends on `project(':core')` and `testFixtures(project(':core'))`; versions only from `gradle/libs.versions.toml`) and add it to the root `settings.gradle`
- [x] 1.2 Record the real sferaTasks API in a WireMock fixture — actual responses for the field-metadata endpoint, list, get, create and patch, including the pagination envelope and the change-timestamp filter — and write down in the module README which of them were observed against the live system and which were inferred
  - **Partially: the fixture exists (`SferaTasksStub`), but nothing in it was observed.** No live sferaTasks was reachable from this environment, so every endpoint, parameter name and response envelope was derived from the API summary in [design.md](./design.md). The README says so in as many words, and names the three most likely mismatches. Replay these tests against recorded real responses before pointing the connector at production.
- [x] 1.3 Confirm `./gradlew :core:checkNoConnectorDependencies` still passes and that `core` gained no dependency on the new module (D6)

## 2. sferaTasks connector — configuration and reads

- [x] 2.1 Connector construction: base URL and bearer token from the environment, never from arguments the core supplies; a missing setting fails at construction with a message naming the variable (N10, D90, D91)
- [x] 2.2 `capabilities()` — partial update supported, id-cursor pagination declared, revisions absent (D83, D108, D119)
- [x] 2.3 `listChanged` against the recorded fixture: `updateDate >= since` as a server-side filter, sort by `updateDate,asc` then `id,asc`, one page per call, opaque cursor carrying `{updateDate, id}` and no page index, no next cursor on the last page (D-C4)
- [x] 2.4 Test: two tasks sharing a change time across a page boundary are both returned, in order, with none skipped — including the resume case, where the cursor is committed between them and reading continues from a fresh connector (D119)
- [x] 2.5 Test: a task updated *between* two page reads causes a re-read, never a skipped neighbour — the failure a page-number cursor would produce (D-C4)
- [x] 2.6 A discarded prefix filling a whole page is logged, so a tie group larger than one page is visible rather than merely slow
  - Implemented (a WARN naming the anchor and the discarded count). The *log line* is not asserted: the module has only `slf4j-api` on its path, and adding a logging backend to the version catalog to assert one message is disproportionate. What is asserted is the behaviour the log describes — a tie group spanning several pages is crossed without losing any of it.
- [x] 2.7 `listIds` over the same enumeration, carrying ids only
- [x] 2.8 `get` returns the native payload with id, change time and deleted lifted out, and empty (not an exception) when sferaTasks answers not-found
- [x] 2.9 Test: a field no mapping names survives unchanged in the returned payload — no canonization, no renaming, no dropping (D6, D104)
- [x] 2.10 `discoverSchema` over sferaTasks' field-metadata endpoint, returning native names as that API spells them, asking on every call and caching nothing (caching is `SchemaCache`'s) (D9, D11)

## 3. sferaTasks connector — writes, failures and declared limitations

- [x] 3.1 `create` posts the resolved draft and returns the new task's id; a response with no usable id raises rather than returning (the core records that id the instant `create` returns)
- [x] 3.2 `update` via `PartialUpdateApplier`: one PATCH carrying only the patch's fields, no read before the write, never a full-task body (D99, D104)
- [x] 3.3 `delete` and the four attachment methods raise `ConnectorException` naming the limitation — no empty list, no silent success (F9, §12)
- [x] 3.4 Failure classification: rate limiting, server errors and timeouts as `TransientConnectorException`, everything else as `ConnectorException`; wrap the API in `ExternalApiGuard` with its retry, rate-limit and circuit-breaker settings (D19, D35)
- [x] 3.5 Test: no credential appears in any returned value, exception message or log line; outbound payloads pass `SecretFieldGuard` (D90, D91)
- [x] 3.6 Module README: what sferaTasks does not offer (deletion, attachments, revision history) and what that means for a flow configured against it

## 4. Contract-suite compliance

- [x] 4.1 `SferaTasksConnectorContractTest extends ConnectorContractTestSuite`, driven by the WireMock fixture, reporting issued requests from the WireMock journal — no check overridden, skipped or weakened
  - Two changes to the suite itself were needed and are carried as a delta on `connector-contract` (see [proposal.md](./proposal.md)): its nested types were `protected`, so no subclass outside `core`'s own package could construct them, and its D4 delete check had no honest answer for a system with no deletion endpoint. Nothing was overridden or skipped in *this* test.
- [x] 4.2 Green suite, including the D99 prohibition (which is only observable through the requests the connector issues)

## 5. Deployment wiring

- [x] 5.1 Contribute the connector as a Spring bean named `sferaTasks`, so the name a flow's side declares resolves to it through `Connectors.byName` (D-C2)
- [x] 5.2 Test: with the module present, the deployed context serves a connector under that name; with the flow naming an unserved connector, the load fails loudly rather than loading nothing
- [x] 5.3 Document the connector's environment variables in [docs/deployment.md](../../../docs/deployment.md)

## 6. Flow activation (core)

- [x] 6.1 `core/.../activation/FlowActivation` with `activate(flowId, document)` and `deactivate(flowId)`, taking the repositories, `FlowConfigService`, `FlowJobScheduler`, `Connectors` and the initial-load interval as constructor arguments
- [x] 6.2 Activation order — resolve both sides' connectors, create the flow row if absent, save through the validating path at the current `config_version`, schedule last (D-A2); a rejected document leaves nothing scheduled
- [x] 6.3 Test: a document that fails validation is not stored and schedules nothing; a side naming an unserved connector fails with a message naming the side and the connector
- [x] 6.4 Schedule exactly `INITIAL_LOAD` and `DEFERRED_TTL_EXPIRY`, with the closed set and its reason expressed in one place (D-A4)
- [x] 6.5 Test: an activated flow has those two jobs scheduled and no poll/merge tick
- [x] 6.6 Intervals: sweep from `DeferredWorkSettings.from(document).sweepInterval()`, backfill cadence from the injected setting (D-A5); test both, including the flow that declares no deferred-work section
- [x] 6.7 Idempotence: re-activating an active flow updates the document and leaves one schedule row per kind carrying the new intervals (D-A3)
- [x] 6.8 Test: re-activating a flow whose load has partly drained leaves `load_progress` untouched, so the next batch resumes rather than restarts
- [x] 6.9 `deactivate` unschedules every kind of that flow and leaves configuration, progress and `entity_pair` rows intact; test that a deactivated flow runs no further batch and that re-activation resumes from the committed cursor
- [x] 6.10 Test in the shape of `SavePathTakesNoFlowLockTest`: activation and deactivation complete while a batch of the same flow holds that flow's advisory lock (D-A6)

## 7. Flow activation wiring (app)

- [x] 7.1 `FlowActivationConfiguration` building `FlowActivation` from the existing beans, with `activation.initialLoadInterval` (default `PT1M`) bound as a property
- [x] 7.2 Test: the deployed context exposes the activation entry point, and a deployment with no datasource still starts (N6)

## 8. End to end

- [x] 8.1 Test harness in `app/src/test`: Testcontainers Postgres, WireMock as sferaTasks, `core`'s `InMemoryConnector` registered as the external side's bean, `testFixtures(project(':core'))` on the app test classpath
- [x] 8.2 The flow document the harness activates: two sides (sferaTasks marked `own`), one entity type, mappings for both sides, and a short backfill interval for the test profile
- [x] 8.3 Create-only scenario: N stub records in; N tasks created in sferaTasks (asserted at the WireMock boundary), N `entity_pair` rows `SYNCED` each carrying its first snapshot (D87), waited on with Awaitility rather than a sleep
- [x] 8.4 Match-then-create scenario: the entity type declares `matchBy`, one task already exists in sferaTasks carrying the key, and the load pairs it instead of duplicating it while creating the rest (D20) — the scenario that drives the real connector's `listChanged`
- [x] 8.5 Test: deactivating mid-backfill stops it, and re-activating finishes it from the committed cursor

## 9. Documentation and bookkeeping

- [x] 9.1 Update [AGENTS.md](../../../AGENTS.md): flow activation now has an owner, `INITIAL_LOAD` and `DEFERRED_TTL_EXPIRY` are scheduled, `deferredWork.sweepInterval` is honoured, and `connectors/` holds its first module — removing the two discharged obligations and leaving the ones this change does not touch
- [x] 9.2 Update [connectors/README.md](../../../connectors/README.md) to point at `sfera-tasks` as the worked example, and [docs/connector-authoring.md](../../../docs/connector-authoring.md) where the first real implementation contradicts or sharpens its guidance
- [x] 9.3 Note in [docs/sync-platform-requirements-v2.0.md](../../../docs/sync-platform-requirements-v2.0.md) that flow activation and deactivation are presupposed (F1, F12) but stated in no numbered decision — the same gap already recorded for matching rules
- [x] 9.4 `./gradlew build` green (705 tests, 0 failures), end-to-end test included
