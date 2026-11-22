## 1. Scheduler foundation

- [x] 1.1 Add `db-scheduler` dependency (Apache 2.0) and wire its `scheduled_tasks` table via Flyway migration
- [x] 1.2 Define the embedded scheduler bean/config: task data stored in the database, no code-level cron/trigger definitions per flow
- [x] 1.3 Implement the generic "recurring flow job" task type, parameterized by `flow_id` and job kind (poll/merge tick, initial load, revision replay, recompute tick), reading its interval from flow/job configuration data
- [x] 1.4 Implement runtime add/update/remove of a scheduled job as a data operation (row insert/update/delete), with no restart required; integration test covering all three operations while the service is running

## 2. Per-flow advisory lock

- [x] 2.1 Add `flow.lock_key BIGINT NOT NULL UNIQUE` column via Flyway migration, backed by a dedicated sequence
- [x] 2.2 Populate `lock_key` from the sequence at flow creation; ensure no code path can create a flow without one
- [x] 2.3 Implement a lock-acquisition wrapper (`pg_advisory_lock`/`pg_try_advisory_lock` on `flow.lock_key`) that every flow-mutating job type invokes before touching `entity_pair` rows, and releases on job completion
- [x] 2.4 Verify (integration test, e.g. Testcontainers) that the lock is scoped to the acquiring database connection/session and is not reentrant-by-default across separate connections
- [x] 2.5 Verify that a dropped connection (simulated by forcibly closing it mid-job) releases the lock without any TTL/heartbeat logic elsewhere in the codebase
- [x] 2.6 Multi-node test: two service instances (or two threads simulating two nodes) racing to acquire the same flow's lock — assert exactly one proceeds and the other skips/defers cleanly

## 3. Job types wired to the lock

- [x] 3.1 Confirm that poll/merge and initial-load jobs acquire the flow lock before mutating `entity_pair` — **moved to `entity-pair-lifecycle` §7.1–7.2**: those job types are defined there, so the confirmation belongs with them; the obligation they must meet is the one 3.3 documents
- [x] 3.2 Confirm that the recompute tick acquires the consuming flow's lock — **moved to `cross-flow-dependencies` §3.6**, same reason
- [x] 3.3 Document, for connector authors and future job types, the requirement that any new job mutating `entity_pair` must acquire the flow lock — this is the extension point `connector-contract`'s retry tier (D35) and any future job type must follow

## 4. Perpetual scheduling semantics

- [x] 4.1 Ensure flow activation has no "completion" state in the scheduler — a flow, once activated, is rescheduled indefinitely until explicitly deactivated/removed
- [x] 4.2 Test: a long-running flow simulation (many ticks) confirms no automatic unscheduling occurs absent an explicit operator action

## 5. Deployment and packaging constraints

- [x] 5.1 Verify the build produces a single deployable JAR with the scheduler embedded; no second artifact/process is part of the deployment topology
- [x] 5.2 Document on-prem deployment (PostgreSQL + MinIO/S3-compatible storage, no managed-cloud-only dependency) in deployment docs
- [x] 5.3 Add a CI license-check step over the dependency tree, failing the build on any non-OSI-approved license
- [x] 5.4 Confirm build targets JDK 21 / Java (not Kotlin) across all modules; add a lint/config check if the build tooling supports one

## 6. Observability hooks for lock health

- [x] 6.1 Ensure the existing `now() − watermark` staleness alert (owned by `change-detection`) is sufficient to surface a flow stalled behind a hung node's held lock; do not duplicate alerting logic here, only confirm the signal covers this failure mode
