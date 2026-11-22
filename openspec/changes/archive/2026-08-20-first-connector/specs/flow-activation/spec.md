## Purpose

Flow activation is how a configured flow starts and stops doing work: it turns a configuration document an analyst wrote into a flow that exists, is validated, and has its jobs scheduled in a running deployment (F1, F12, D33), and it is the only place that decides which of a flow's job kinds are scheduled at all.

## ADDED Requirements

### Requirement: Activating a flow stores its configuration and schedules its work

The system SHALL offer one entry point that, given a flow id and a configuration document, creates the flow if it does not exist, stores the document through the validating save path (F3, D11), and schedules that flow's jobs (D33). A flow that is not fully activated SHALL NOT be observable as one doing work: if any step fails, nothing of that flow is scheduled.

#### Scenario: A flow that did not exist before

- **WHEN** activation is called with a flow id no row carries and a valid document
- **THEN** a flow row exists carrying a unique advisory-lock key (D120), the document is stored as that flow's configuration, and the flow's jobs are scheduled

#### Scenario: A document validation rejects

- **WHEN** the document fails envelope, section or cross-section validation
- **THEN** activation fails reporting those violations, the document is not stored, and no job of that flow is scheduled

#### Scenario: Activation takes effect without a restart

- **WHEN** a flow is activated against a service that is already running
- **THEN** that flow's initial load begins on the scheduler's next due execution, with no restart and no redeploy (F12)

### Requirement: Activation refuses a flow this deployment cannot serve

Activation SHALL fail, naming the side and the connector, when either side of the flow declares a connector name no connector in this deployment serves — and SHALL schedule nothing for that flow. A flow whose connector is missing cannot do work: every batch would fail under that flow's advisory lock, tick after tick, and the failure would surface as a recurring job error rather than as the deployment mistake it is.

#### Scenario: A side names an unserved connector

- **WHEN** activation is called for a document whose side `B` declares a connector this deployment does not serve
- **THEN** activation fails with a message naming side `B` and that connector name, and no job of that flow is scheduled

### Requirement: Only job kinds with a working handler are scheduled

Activation SHALL schedule exactly those job kinds whose handler performs work today — the initial load and the deferred-work TTL sweep — and SHALL NOT schedule the poll/merge tick until `change-detection` gives it a body. A tick whose handler does nothing still takes the flow's advisory lock for its duration and competes with the backfill for it (D34).

#### Scenario: What an activated flow has scheduled

- **WHEN** a flow is activated
- **THEN** it has exactly two scheduled jobs — its initial load and its deferred-work sweep — and no poll/merge tick

### Requirement: Scheduled intervals are declared, never invented at the activation site

The interval of a scheduled job SHALL come from a declared setting: from the flow's own configuration where a registered section declares one, and otherwise from a documented deployment-level setting. The deferred-work sweep SHALL run at the flow's declared `deferredWork.sweepInterval`, or at that section's own default where the flow declares none. The initial load's batch cadence — which no section declares, because how often a backfill takes the flow's lock is a deployment throughput question rather than an analyst's — SHALL come from a deployment setting with a documented default.

#### Scenario: A flow declaring a sweep interval

- **WHEN** a flow whose configuration declares a deferred-work sweep interval is activated
- **THEN** its sweep job is scheduled at that interval

#### Scenario: A flow declaring none

- **WHEN** a flow whose configuration omits the deferred-work section is activated
- **THEN** its sweep job is scheduled at the default that section defines, and activation succeeds

#### Scenario: The backfill's cadence is a deployment setting

- **WHEN** a deployment overrides the initial-load batch interval
- **THEN** flows activated by it schedule their initial load at that interval, and a deployment that overrides nothing gets the documented default

### Requirement: Re-activating an active flow updates it rather than duplicating it

Activating a flow that is already active SHALL replace its stored configuration through the same validating save path — ordered against concurrent editors by the configuration version, as the save path already requires — and SHALL leave exactly one scheduled job per scheduled kind, carrying the intervals the new document declares.

#### Scenario: Activation runs a second time with a changed interval

- **WHEN** an active flow is activated again with a document declaring a different sweep interval
- **THEN** exactly one sweep job exists for that flow and it carries the new interval, and exactly one initial-load job exists

#### Scenario: Re-activation does not restart a backfill in progress

- **WHEN** an active flow whose initial load has partly drained is activated again
- **THEN** the load's committed progress is untouched and the next batch resumes from it rather than from the first page

### Requirement: Deactivation stops a flow's work and preserves its state

Deactivating a flow SHALL remove every job scheduled for it and SHALL leave its configuration document, its load progress and its `entity_pair` rows intact. Deactivation SHALL be safe against a job of that flow that is executing at the time: it either removes the schedule or reports that the execution is in flight, and never leaves the flow both unscheduled and mid-execution without saying so.

#### Scenario: A deactivated flow does no further work

- **WHEN** an active flow is deactivated
- **THEN** no job of that flow is scheduled, and no further batch of it runs

#### Scenario: Re-activating a deactivated flow resumes it

- **WHEN** a flow deactivated mid-backfill is activated again
- **THEN** its load continues from the cursor its last batch committed, and no record it already paired is loaded a second time

### Requirement: Activation takes no flow advisory lock

Activation and deactivation SHALL NOT take the flow's advisory lock. They mutate no `entity_pair` row, and the lock is held for a whole job's duration, so taking it would queue an operator's activation behind that flow's running batch (D34) — the same exception the configuration save path already carries.

#### Scenario: Activating while a batch of the same flow runs

- **WHEN** a batch of a flow is executing under that flow's advisory lock
- **THEN** an activation or deactivation of that flow completes without waiting for the batch to finish

### Requirement: An activated flow completes its backfill end to end

A flow activated in a deployed service SHALL, without any further intervention, load its external side, create the counterparts its configuration calls for through the connector serving its own side, and leave each loaded record paired with its counterpart in the synchronized state carrying its first snapshot (D87).

#### Scenario: The first end-to-end backfill

- **WHEN** a flow is activated whose external side serves a fixed set of records and whose own side is served by a real connector
- **THEN** each of those records exists as an entity in the own system, each has an `entity_pair` row naming both sides in the synchronized state with a snapshot of what was written, and the load reports the entity type complete
