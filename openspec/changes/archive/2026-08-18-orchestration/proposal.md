## Why

Every scheduled unit of work in the platform — poll/merge ticks, initial load, revision replay, cross-flow-lookup recompute — needs somewhere to live, and needs a guarantee that two nodes never mutate the same flow's `entity_pair` rows at once. The requirements doc commits to a single deployable JAR with no separate orchestrator process (N6) and to supporting multiple concurrently running instances behind a shared database (N11). Those two commitments only stay compatible if scheduling is embedded in the service itself and per-flow exclusivity is enforced structurally, not by convention. Without this capability, "add a flow" would mean a deploy instead of a config row (F12), and multi-node deployment would silently corrupt state instead of scaling it (D34).

## What Changes

- Introduce a persistent, embedded scheduler: schedule lives in task data, not code, so adding, changing, or removing a scheduled flow/job is a runtime data operation, never a service restart (D33, F12).
- Require every scheduled unit of work to declare which flow it mutates, so exclusivity can be enforced generically across job types (poll/merge tick, initial load, revision replay, cross-flow-lookup recompute tick).
- Require per-flow processing exclusivity via a Postgres advisory lock, held for the duration of any job that mutates that flow's `entity_pair` rows, tied to the database connection so it releases automatically on node crash or connection drop — no separate TTL or heartbeat (D34).
- Require the advisory lock key to be a dedicated `flow.lock_key BIGINT NOT NULL UNIQUE` column populated from a sequence at flow creation, not a hash of `flow_id`, to structurally eliminate lock-key collisions between distinct flows (D120).
- Establish that per-pair locking (`SELECT ... FOR UPDATE`) is unnecessary given flow-level exclusivity, and that concurrency within a lock-holding node (multiple scopes, multiple entities) is in-process, not a cross-node race (D34).
- Commit the platform to a single deployable artifact (one JAR, embedded scheduler, no separately deployed orchestrator process) as a permanent architectural constraint, not an MVP shortcut (N6).
- Commit the platform to on-prem deployability (N1), a JVM/Java runtime (N5, per the 2.8 changelog's Kotlin-to-Java correction), and OSI-compatible licensing for every dependency (N4).
- Frame perpetual sync (F1) as the scheduler's operating assumption: every activated flow is treated as permanently scheduled, never as a one-time migration job that reaches a "done" state.
- Establish horizontal scaling and fault tolerance via multiple concurrently running service instances behind a shared database, with exclusivity enforced per-flow rather than per-service (N11 + D34 combined into one mechanism).

## Capabilities

### New Capabilities
- `orchestration`: the embedded, persistent scheduler and per-flow processing exclusivity mechanism that make safe multi-node deployment of a single-JAR service possible, plus the deployment constraints (on-prem, single artifact, OSI licensing, JVM/Java) the whole platform commits to.

## Impact

- Foundational/infrastructural: `orchestration` has no dependency on any other capability in this platform to exist first. It is depended upon: `entity-pair-lifecycle` (poll/merge ticks and initial load run as scheduled jobs under this capability's exclusivity guarantee), `connector-contract` (its db-scheduler-based retry tier, D35, builds on the scheduler this capability introduces), and `cross-flow-dependencies` (the recompute-tick job, D102, is a scheduled job under this capability's mechanism).
- Source: `docs/sync-platform-requirements-v2.0.md` §3 (F1, F12), §4 (N1, N4, N5, N6, N11), §6.5 ("Моносервис с встроенным планировщиком"), §7.8 (D33, D34, D120), §8.1 (stack table), §8.2 (rejected alternatives), 2.8/2.4 changelog entries.
