## Purpose

Adds the deferred-TTL expiry job to the closed set of scheduled work that mutates a flow's `entity_pair` rows, so that expiring a `DEFERRED` pair runs under the same per-flow advisory lock as every other such job (D34) instead of arranging its own timer.

## MODIFIED Requirements

### Requirement: Per-flow processing exclusivity across multiple instances
The platform SHALL support multiple service instances running concurrently behind a shared database, for horizontal scaling and fault tolerance (N11). Exclusivity SHALL be enforced per-flow, not per-service: any job that mutates a flow's `entity_pair` rows — poll/merge tick, initial load, revision replay, a cross-flow-lookup recompute tick for the consuming flow, or the deferred-TTL expiry sweep — SHALL acquire that flow's advisory lock before mutating rows and SHALL hold it for the job's duration, so that at most one node mutates a given flow's pairs at any point in time (D34). A new kind of such work SHALL be added as a new job kind with its handler, never as a scheduler, timer or connection of its own.

#### Scenario: Multiple instances started behind a shared database
- **WHEN** two or more service instances are started against the same database
- **THEN** they SHALL run concurrently and share the total scheduled workload across flows, without requiring a designated primary instance

#### Scenario: Two nodes race to process the same flow
- **WHEN** two service instances concurrently attempt to run a scheduled job that mutates the same flow's `entity_pair` rows
- **THEN** exactly one instance SHALL acquire that flow's lock and proceed; the other SHALL skip or defer its attempt for that cycle, and no interleaved writes to that flow's pairs SHALL occur across the two instances

#### Scenario: Deferred pairs expire under the flow's lock
- **WHEN** the TTL of a flow's `DEFERRED` pairs elapses and those pairs have to move to `ERROR` (D12, D30)
- **THEN** the expiry SHALL run as a scheduled job of its own kind for that flow, acquiring the flow's advisory lock like any other job that mutates its pairs, and SHALL NOT expire pairs from a timer outside the scheduler
