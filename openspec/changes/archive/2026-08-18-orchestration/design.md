## Context

The platform is a permanently-running sync engine (F1), not a batch migration tool — every flow, once activated, needs a home for its recurring work (poll/merge ticks, initial load, revision replay, and — once `cross-flow-dependencies` exists — recompute ticks) for the life of the integration. Two deployment commitments constrain the design simultaneously: N6 fixes the artifact shape to a single JAR with no separately deployed orchestrator, and N11 (added in the 2.4 changelog) explicitly allows multiple instances of that JAR to run concurrently behind a shared database for scaling and fault tolerance. The requirements doc is explicit that these two are not in tension: N6 describes artifact composition, not replica count (§6.5). This capability is what reconciles them — an embedded scheduler plus a locking mechanism that makes "any node can pick up any flow's work, but only one node touches a given flow's rows at a time" hold without an external coordinator.

This capability is foundational: `entity-pair-lifecycle`'s poll/merge ticks and initial load, `connector-contract`'s retry tier (D35), and `cross-flow-dependencies`'s recompute tick all run as scheduled jobs under the mechanism defined here, but none of their domain logic is needed to define the scheduler and the lock. It has no dependency of its own on those capabilities.

## Goals / Non-Goals

**Goals:**
- A scheduler that is data-driven (schedule lives in rows, not code) and requires no restart to add, change, or remove a scheduled job (D33, F12).
- A locking mechanism that gives per-flow mutual exclusion across nodes with no separate liveness protocol (no TTL, no heartbeat) — correctness falls out of the database connection's own lifecycle (D34).
- A lock key design that makes flow-to-flow collision structurally impossible, not merely statistically unlikely (D120).
- A single-artifact deployment story that stays true under horizontal scaling (N6 + N11 reconciled, not traded off against each other).

**Non-Goals:**
- Designing the specific job bodies (poll/merge logic, initial-load cursoring, revision replay sequencing, cross-flow-lookup recompute logic) — those belong to `entity-pair-lifecycle`, `connector-contract`, and `cross-flow-dependencies` respectively. This capability only defines the scheduling substrate and the exclusivity contract those jobs must honor.
- A general-purpose workflow/orchestration engine, durable-execution semantics, or a UI for schedule management (N8 explicitly excludes an operator UI in v1).
- Per-pair (row-level) locking — deliberately rejected in favor of flow-level exclusivity (D34); see Decisions below.

## Decisions

**db-scheduler over a separate orchestrator process, and over the alternatives evaluated (§8.2).** The requirements doc rejects a standalone orchestrator on the same grounds it rejects each alternative evaluated for the scheduling role:
- *Temporal* — rejected: would duplicate `entity_pair` as the source of truth for pair state (the doc requires pair state to be a first-class queryable entity for incident diagnosis, §6.5), adds an infrastructure component N6 forbids, and introduces workflow-determinism pitfalls the domain doesn't need.
- *Camunda 7 CE* — rejected: end-of-life since October 2025, repository archived; not a viable long-term dependency for a system meant to run for years (F1).
- *JobRunr* — rejected: LGPL v3 is copyleft in a way the project avoids for embedded libraries, and its built-in dashboard is unneeded functionality given N8 (no operator UI in v1).
- *Quartz* — rejected: verbose API with no functional advantage over db-scheduler for this platform's needs.
- *n8n, Airbyte* — rejected: Fair Code / Elastic License 2.0 (not OSI, violates N4), and neither has a notion of persistent pair state.
- *SymmetricDS* — rejected on N2 grounds (operates via database triggers, which the platform's REST-only transport model excludes), not primarily a scheduling concern, but ruled out in the same architectural pass.

db-scheduler is cluster-safe by construction — task capture happens through the database, guaranteeing single-node execution of a given task without an external coordinator (§8.1) — which is exactly the primitive N11's multi-instance operation needs. This is why §6.5 states multi-node operation "does not contradict" the single-JAR commitment: db-scheduler's cluster safety is what makes N11 possible without violating N6.

**Flow-level advisory lock over per-pair (`SELECT ... FOR UPDATE`) locking (D34).** `entity_pair` rows belong to exactly one flow and are only ever mutated during that flow's processing. Locking at the flow level is therefore sufficient for exclusivity and strictly cheaper than locking every pair row touched in a tick — it also naturally covers jobs (initial load, revision replay, recompute tick) that don't map cleanly onto a single pair-row unit of work. Per-pair locking was considered and rejected as redundant machinery once flow-level exclusivity holds.

**Connection-scoped advisory lock over a TTL/heartbeat scheme.** A lease-with-heartbeat design (common in distributed schedulers) requires tuning a heartbeat interval and a TTL, and creates a window — between the last heartbeat and TTL expiry — where a crashed node's lock is known-stale but not yet reclaimable. Tying the lock to the database session sidesteps this entirely: PostgreSQL releases session-level advisory locks when the connection closes, for any reason (clean shutdown, crash, network partition), so the lock's lifetime is exactly the node's ability to talk to the database — no separate liveness signal to get wrong.

**Dedicated `lock_key` column over `hash(flow_id)` (D120, closing a 2.7 review finding).** The original design advisory-locked on a hash of `flow_id`. Hashing an arbitrary identifier into the 64-bit advisory-lock keyspace leaves a nonzero collision probability between two unrelated flows. Because a lock-exclusivity violation manifests as "rare, non-reproducible discrepancies" (D34's own words) — a defect class that is expensive precisely because it doesn't reproduce on demand — the fix is to eliminate the possibility structurally: a `BIGINT UNIQUE` column populated from a sequence at flow creation cannot collide, by construction, regardless of how many flows exist.

## Risks / Trade-offs

- **Advisory lock held by a hung (not crashed) node.** If a node holding a flow's lock hangs or degrades without its database connection dropping, the lock is not released, and no other node can take over that flow's processing — the flow stalls until the connection is torn down by some other means (network timeout, process kill, restart). Mitigated operationally, not structurally: the platform relies on the existing watermark-staleness alert (`now() − watermark` growing, D43) to surface a stalled flow; there is no automatic lock preemption, which is an accepted trade-off in exchange for not needing a heartbeat protocol.
- **Multi-instance operation means "any node can run any flow's job," which increases the chance that transient per-node issues (a bad deploy on one node, a local resource exhaustion) surface as flow-specific symptoms that look node-independent when they aren't.** No dedicated mitigation beyond standard per-node observability (Micrometer/OTel, owned outside this capability); noted here because it's a direct consequence of N11's design.

## Open Questions

None identified as genuinely deferrable — the scheduler mechanism, lock design, and deployment constraints are all fully specified by D33, D34, D120, N1, N4, N5, N6, and N11 in the source requirements doc, with no open decision left for implementation to resolve.
