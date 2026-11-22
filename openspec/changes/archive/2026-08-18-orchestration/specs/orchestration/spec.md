## Purpose

Defines the embedded, persistent scheduler and per-flow processing exclusivity that make safe multi-node deployment of a single-JAR service possible, plus the deployment constraints (on-prem, single artifact, OSI licensing, JVM/Java) the whole platform commits to.

## ADDED Requirements

### Requirement: Persistent embedded scheduler
The scheduler SHALL be persistent and embedded within the service process. A scheduled job's configuration SHALL be stored as data, not as code, so that adding a new scheduled flow is a data insert rather than a code change (D33).

#### Scenario: Flow added via configuration row
- **WHEN** a new flow's schedule is added as a data row
- **THEN** the embedded scheduler SHALL begin executing it without requiring a code change, rebuild, or redeploy of the service

### Requirement: Runtime schedule mutation without restart
A scheduled job SHALL be added, changed, or unscheduled at runtime, without a service restart (F12).

#### Scenario: Poll interval changed at runtime
- **WHEN** an operator updates a flow's schedule (e.g. poll interval) or removes a flow's schedule entirely
- **THEN** the change SHALL take effect on the scheduler's next evaluation, with no service restart required

### Requirement: Per-flow processing exclusivity across multiple instances
The platform SHALL support multiple service instances running concurrently behind a shared database, for horizontal scaling and fault tolerance (N11). Exclusivity SHALL be enforced per-flow, not per-service: any job that mutates a flow's `entity_pair` rows — poll/merge tick, initial load, revision replay, or a cross-flow-lookup recompute tick for the consuming flow — SHALL acquire that flow's advisory lock before mutating rows and SHALL hold it for the job's duration, so that at most one node mutates a given flow's pairs at any point in time (D34).

#### Scenario: Multiple instances started behind a shared database
- **WHEN** two or more service instances are started against the same database
- **THEN** they SHALL run concurrently and share the total scheduled workload across flows, without requiring a designated primary instance

#### Scenario: Two nodes race to process the same flow
- **WHEN** two service instances concurrently attempt to run a scheduled job that mutates the same flow's `entity_pair` rows
- **THEN** exactly one instance SHALL acquire that flow's lock and proceed; the other SHALL skip or defer its attempt for that cycle, and no interleaved writes to that flow's pairs SHALL occur across the two instances

### Requirement: Advisory lock tied to connection, no separate TTL
The per-flow advisory lock SHALL be tied to the database connection that acquired it and SHALL release automatically when that connection drops or the holding node crashes, without relying on a separate TTL or heartbeat mechanism (D34).

#### Scenario: Lock-holding node crashes mid-job
- **WHEN** the node holding a flow's advisory lock crashes or loses its database connection while a job is in progress
- **THEN** the lock SHALL release automatically as a consequence of the connection closing, and SHALL become acquirable by another instance without waiting for any TTL to expire

### Requirement: Per-pair locking is unnecessary given flow-level exclusivity
Given per-flow exclusivity, the platform SHALL NOT require row-level locking (e.g. `SELECT ... FOR UPDATE`) on individual `entity_pair` rows to prevent cross-node races. Concurrent processing of multiple scopes or multiple entities within one flow SHALL be in-process concurrency on the lock-holding node, not a cross-node race (D34).

#### Scenario: Multiple scopes of one flow processed concurrently
- **WHEN** the node holding a flow's lock processes multiple scopes of that flow at the same time
- **THEN** it SHALL do so as in-process concurrency without acquiring additional per-pair database locks, and no other node SHALL concurrently mutate that flow's pairs while the lock is held

### Requirement: Advisory lock key is a dedicated unique column
The advisory lock key used to enforce per-flow exclusivity SHALL be a dedicated `flow.lock_key BIGINT NOT NULL UNIQUE` column, populated from a sequence at flow creation. It SHALL NOT be derived by hashing `flow_id`, so that two distinct flows can never be assigned colliding lock keys (D120).

#### Scenario: New flow is created
- **WHEN** a new flow is created
- **THEN** it SHALL be assigned a `lock_key` value from a sequence that is unique across all flows, structurally precluding a lock-key collision with any other flow

### Requirement: Perpetual scheduling, no final cutover
The scheduler SHALL treat every activated flow as permanently scheduled. It SHALL provide no mechanism for marking a flow's synchronization "complete" or for a final cutover away from the scheduler (F1).

#### Scenario: Flow continues running indefinitely
- **WHEN** a flow is activated and has been synchronizing successfully for an extended period
- **THEN** it SHALL remain on the schedule and continue executing its ticks indefinitely, until an operator explicitly deactivates or removes it — the scheduler SHALL NOT stop scheduling it on the basis of reaching some "migration complete" state

### Requirement: Single deployable artifact
The platform SHALL ship as a single deployable artifact — one JAR with the scheduler embedded — with no separate orchestrator process deployed alongside it (N6).

#### Scenario: Platform is deployed
- **WHEN** the platform is deployed to an environment
- **THEN** deployment SHALL require starting exactly one service artifact, with no separate scheduler, orchestrator, or workflow-engine process to install or operate alongside it

### Requirement: On-prem deployability
The platform SHALL be deployable in an on-premises environment (N1).

#### Scenario: Deployment with only self-hosted infrastructure
- **WHEN** the platform is deployed using only self-hosted PostgreSQL and S3-compatible object storage, with no internet-facing managed cloud service
- **THEN** it SHALL start and operate normally, with no hard dependency on any cloud provider's managed service

### Requirement: OSI-compatible licensing for every dependency
Every dependency of the platform SHALL be under an OSI-approved open source license (N4).

#### Scenario: New dependency evaluated
- **WHEN** a new dependency is evaluated for inclusion in the platform
- **THEN** it SHALL be OSI-license-compatible before it may be added, and a dependency under a non-OSI license (e.g. a source-available or Elastic-style license) SHALL be rejected

### Requirement: JVM runtime in Java
The platform's runtime SHALL target the JVM, implemented in Java (N5; the requirements doc's 2.8 changelog corrects the runtime language from the originally specified Kotlin to Java, to align with the project's existing conventions).

#### Scenario: New core module implemented
- **WHEN** a new module of the core service is implemented
- **THEN** it SHALL target the JVM (JDK 21) and SHALL be written in Java, not Kotlin or another JVM language
