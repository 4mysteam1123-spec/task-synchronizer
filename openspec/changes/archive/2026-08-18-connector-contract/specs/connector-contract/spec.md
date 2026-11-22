## Purpose

Defines the narrow, uniform contract every connector implements to bridge an external system to the canonical model — discovery, paginated change listing, capabilities-flagged patch-based writes, and credential handling that never touches the core.

## ADDED Requirements

### Requirement: Uniform connector interface
A connector SHALL implement exactly one contract surface regardless of the external system it bridges: `discoverSchema`, `listChanged(scope, since)`, `get`, `create`, `update(id, patch)`, `delete`, `listIds(scope)`, attachment operations, and `capabilities` (D8). The core SHALL NOT require a connector-specific extension to this surface to integrate a new system.

#### Scenario: New connector implements the standard surface only
- **WHEN** a connector for a new external system is added to the platform
- **THEN** it SHALL expose `discoverSchema`, `listChanged`, `get`, `create`, `update`, `delete`, `listIds`, attachment operations, and `capabilities`, and the core SHALL be able to drive that connector through no other method

#### Scenario: Core drives any connector identically
- **WHEN** the sync engine executes a poll-and-merge cycle for a flow
- **THEN** it SHALL invoke the connector only through the contract methods, without branching on which external system the connector implements

### Requirement: Runtime schema discovery with change detection
A connector SHALL support discovering the external system's current field schema at runtime via `discoverSchema`, rather than relying on a schema fixed at connector build time (D9). The core SHALL cache discovered schema and SHALL detect when a subsequent discovery differs from the cached version.

#### Scenario: External system adds a custom field
- **WHEN** an administrator of the external system adds a new custom field and `discoverSchema` is next invoked
- **THEN** the newly discovered field SHALL become available for mapping configuration without a connector code change or redeploy

#### Scenario: Repeated discovery with no schema change
- **WHEN** `discoverSchema` is invoked again and the external schema has not changed since the last discovery
- **THEN** the core SHALL serve the cached schema rather than treating the call as a change

### Requirement: Rate-limit resilience
A connector SHALL protect the external API from being overwhelmed by the sync engine's request volume through request throttling, exponential backoff with jitter on rate-limit responses, and a circuit breaker that stops issuing requests to a persistently failing external API (D19).

#### Scenario: External API returns rate-limit responses
- **WHEN** the external API responds with a rate-limit signal (e.g. HTTP 429) during a poll or write cycle
- **THEN** the connector SHALL back off with jitter before retrying, rather than retrying immediately or failing the cycle outright

#### Scenario: External API fails persistently
- **WHEN** the external API returns errors on a sustained sequence of requests
- **THEN** the connector's circuit breaker SHALL open and stop issuing further requests until the external API is judged healthy again

### Requirement: Two-level retry handling
Transient failures against an external system SHALL be retried at two independent levels: in-process retries for failures within a single scheduled execution, and scheduler-level retries that survive a service restart or node failure (D35).

#### Scenario: Transient failure within a single execution
- **WHEN** a connector call fails with a transient error (e.g. a timeout) during a scheduled task's execution
- **THEN** the in-process retry mechanism SHALL retry the call without requiring the scheduled task itself to be re-run from the scheduler

#### Scenario: Node crashes mid-task
- **WHEN** the node executing a scheduled task crashes or is killed before the task completes
- **THEN** the scheduler SHALL be able to retry the task on a subsequent run without requiring manual intervention

### Requirement: Connector-owned credential lifecycle
Acquiring, storing, and rotating credentials for an external system SHALL be entirely the responsibility of the connector implementation; the core SHALL NOT participate in credential acquisition, storage, or transport, and SHALL NOT be aware of the mechanism (secret manager, environment variable, restricted file, or other) a connector uses to obtain them (D90, N10).

#### Scenario: Connector obtains its own credentials
- **WHEN** a connector is deployed and needs to authenticate to its external system
- **THEN** it SHALL obtain the credential through a mechanism of its own choosing and pass it directly to its own external-system client, without requesting it from or reporting it to the core

#### Scenario: Core has no credential-handling code path
- **WHEN** the core's request/response flow to a connector is inspected
- **THEN** it SHALL contain no field, parameter, or code path dedicated to carrying a credential value

### Requirement: Secrets excluded from core-managed artifacts
A connector SHALL guarantee that no field carrying a secret (authorization token, service header, or similar) is ever mapped into a canonical entity field, and consequently that no such value can appear in flow configuration, a canonical entity, a persisted snapshot, `operation_log`, or `sync_incident` (D91).

#### Scenario: Connector's native representation includes an auth header value
- **WHEN** a connector's native external-system response includes a field carrying an authorization token or credential
- **THEN** that field SHALL NOT be mapped to any canonical field, and SHALL therefore never appear in a snapshot, `operation_log` entry, or `sync_incident` record

### Requirement: Explicit, opaque scope parameter
`listChanged` and `listIds` SHALL accept `scope` as an explicit, required parameter carrying a flow-configured JSON fragment (`ScopeDescriptor`). The core SHALL pass `scope` through without interpreting its contents; the connector SHALL be solely responsible for validating and applying it as a filter against the external API (D98).

#### Scenario: Flow declares multiple named scopes
- **WHEN** a flow configures more than one named scope for an entity type
- **THEN** the core SHALL invoke `listChanged`/`listIds` once per scope, passing each scope's opaque configuration fragment unmodified to the connector

#### Scenario: Core does not interpret scope content
- **WHEN** a scope descriptor is passed to a connector
- **THEN** the core SHALL treat its contents as opaque JSON and SHALL NOT branch its own behavior on any field inside it

### Requirement: Patch-based update, whole-entity create
`update(id, patch)` SHALL receive only the canonical fields that changed relative to the last persisted snapshot, expressed as a patch (diff computed via RFC 6902 / zjsonpatch); it SHALL NOT receive a full entity, and a connector SHALL NOT perform a full overwrite of the external entity when applying it. `create` SHALL continue to receive the complete entity, since no snapshot exists yet at creation time (D99).

#### Scenario: Single field changes since last snapshot
- **WHEN** exactly one canonical field of an entity pair has changed since the last snapshot
- **THEN** `update` SHALL receive a patch containing only that field's change, and the connector SHALL translate it into a partial write (partial PUT, PATCH, or targeted call) that leaves unmapped external fields untouched

#### Scenario: Connector attempts a full overwrite
- **WHEN** a connector implementation is reviewed for how it applies an `update` patch
- **THEN** it SHALL NOT issue a request that replaces the entire external entity, since doing so would discard external fields outside the flow's mapping

#### Scenario: New entity is created
- **WHEN** the sync engine creates a new entity pair because no prior snapshot exists
- **THEN** `create` SHALL receive the complete canonical entity, not a patch

### Requirement: Fully resolved patch values
Every value inside a `CanonFieldChange` passed to `update` SHALL already be fully resolved by the core (enum mapping, user resolution, cross-flow lookup, or other intermediate business logic) before it reaches the connector. A connector SHALL NOT implement its own enum-mapping or user-resolution logic; its role SHALL be limited to translating a `canonField` into the corresponding external API call and passing the resolved value through unchanged (D104).

#### Scenario: Enum field changes
- **WHEN** a canonical `enum`-kind field changes and is included in an `update` patch
- **THEN** the `CanonFieldChange` delivered to the connector SHALL carry the already-mapped native enum value, and the connector SHALL NOT perform its own enum lookup

#### Scenario: Connector receives an unresolved value
- **WHEN** a connector implementation is reviewed
- **THEN** it SHALL contain no logic that resolves an enum code or a user identity from a canonical value — that resolution SHALL already be complete in every `CanonFieldChange` it receives

### Requirement: Partial-update capability and concurrency guard
`capabilities` SHALL include a boolean `supportsPartialUpdate` flag. When `true`, the connector SHALL guarantee `update` requires no read of current state before writing. When `false`, the connector SHALL perform its own read-modify-write and SHALL guard it with the external system's native optimistic-concurrency mechanism (e.g. ETag, version number) where the external system provides one; a version conflict detected at write time SHALL be classified as a `CONCURRENT_MODIFICATION` incident. Where the external system provides no optimistic-concurrency mechanism, the resulting race window SHALL be treated as a documented limitation, not silently accepted behavior (D108).

#### Scenario: Connector declares supportsPartialUpdate true
- **WHEN** a connector's `capabilities` reports `supportsPartialUpdate: true`
- **THEN** the core SHALL be able to rely on `update` never requiring the connector to read the entity's current state first

#### Scenario: Connector declares supportsPartialUpdate false and detects a version conflict
- **WHEN** a connector with `supportsPartialUpdate: false` performs its read-modify-write and the external system rejects the write due to a version mismatch
- **THEN** the connector SHALL report a `CONCURRENT_MODIFICATION` incident rather than silently overwriting the intervening external change

#### Scenario: External system offers no concurrency mechanism
- **WHEN** a connector with `supportsPartialUpdate: false` targets an external system that provides no ETag, version number, or equivalent
- **THEN** the race window between the connector's read and write SHALL be documented as a known limitation of that connector

### Requirement: Structural diff for many-cardinality link fields
For a canonical field with `kind: link` and `cardinality: many`, the `CanonFieldChange` delivered to `update` SHALL carry a structural operation — `{added: [...], removed: [...]}` — computed by the core as a diff against the last snapshot, rather than a single fully-resolved array value. A connector SHALL apply the change via the external system's available add/remove operations (or reconstruct the equivalent bulk result from `added`/`removed` if the external system supports bulk replace), and SHALL NOT be required to read the external system's current link state to compute the diff itself. `create` SHALL continue to receive the full resolved list for such a field, since no snapshot exists yet (D117).

#### Scenario: Many-cardinality link field changes on update
- **WHEN** elements are added to and removed from a `cardinality: many` link field since the last snapshot
- **THEN** the `CanonFieldChange` delivered to `update` SHALL contain the added and removed elements separately, and SHALL NOT contain a single merged array that the connector must diff against external state itself

#### Scenario: Many-cardinality link field on create
- **WHEN** a new entity with a `cardinality: many` link field is created
- **THEN** `create` SHALL receive the full resolved list of linked elements, not an `added`/`removed` structure

### Requirement: New integrations require no core changes
Adding a new integration SHALL require only a new connector implementation plus flow configuration; it SHALL NOT require a change to the sync engine core (F2).

#### Scenario: Third external system is integrated
- **WHEN** a team adds a connector and flow configuration for a third external system not previously integrated
- **THEN** no modification to the core sync engine SHALL be required for that system to begin syncing

### Requirement: REST-only access to external systems
A connector SHALL access its external system exclusively through that system's REST API; direct database access to an external product SHALL NOT be used (N2).

#### Scenario: Connector implementation is reviewed for transport
- **WHEN** a connector's implementation is reviewed
- **THEN** it SHALL contain no direct database connection to the external product, only REST calls
