## 1. Contract interface and capabilities model

- [x] 1.1 Define the `Connector` interface: `discoverSchema`, `listChanged(scope, since)`, `get`, `create`, `update(id, patch)`, `delete`, `listIds(scope)`, attachment operations (D8)
- [x] 1.2 Define the `capabilities` descriptor type, including `supportsPartialUpdate: Boolean` (D108) — model as a sealed interface/record set (JDK 21 sealed types) so capability flags are exhaustively handled at compile time
- [x] 1.3 Define `ScopeDescriptor` as an opaque JSON value type passed unmodified from flow config to `listChanged`/`listIds` (D98)
- [x] 1.4 Unit test: core code paths compile and operate against the interface without any connector-specific branching

## 2. Schema discovery

- [x] 2.1 Implement `discoverSchema` cache with change detection (D9)
- [x] 2.2 Wire discovered schema into the config-validation path (coordinate with `mapping-config` and `canon-model`, which validate mapping config against live schemas)
- [x] 2.3 Integration test: schema change is detected on next discovery and does not require connector redeploy to become mappable

## 3. Patch construction and delivery

- [x] 3.1 Implement snapshot-diff patch computation (RFC 6902 / zjsonpatch) that produces `CanonFieldChange[]` for `update` (D99)
- [x] 3.2 Implement the `{canonField, kind, nativeValue}` base `CanonFieldChange` shape (D104)
- [x] 3.3 Implement the `{canonField, kind: "link", cardinality: "many", added, removed}` structural shape for many-cardinality link fields (D117)
- [x] 3.4 Implement `create` payload construction as a full resolved entity (no diffing) (D99)
- [x] 3.5 Unit test: patch for a single changed scalar field contains only that field
- [x] 3.6 Unit test: patch for a many-cardinality link field contains `added`/`removed`, not a merged array
- [x] 3.7 Contract test (per connector implementation, reusable base suite): connector never issues a full-entity overwrite call in response to `update`

## 4. Rate limiting, backoff, circuit breaker

- [x] 4.1 Provide a reusable Resilience4j-based rate-limiter/backoff/circuit-breaker wrapper connectors can apply around their external API client (D19)
- [x] 4.2 Integration test (WireMock): simulated 429 responses trigger backoff with jitter, not immediate retry
- [x] 4.3 Integration test: sustained failures open the circuit breaker and stop further calls until recovery

## 5. Two-level retries

- [x] 5.1 Wire in-process Resilience4j retry policy around connector calls within a single scheduled execution (D35)
- [x] 5.2 Confirm db-scheduler's own retry/re-run behavior covers the cross-restart level (D35) — document the split of responsibility between the two levels
- [x] 5.3 Integration test: task killed mid-execution is retried by the scheduler on next run without manual intervention

## 6. Capability-gated update semantics

- [x] 6.1 Implement the `supportsPartialUpdate: true` path: direct patch-to-API translation, no read-before-write (D108)
- [x] 6.2 Implement the `supportsPartialUpdate: false` reference path: read-modify-write guarded by native optimistic concurrency (ETag/version) where available (D108)
- [x] 6.3 Implement `CONCURRENT_MODIFICATION` incident classification on detected version conflict (D108, extends D70's classifier set — coordinate with the incident-handling capability that owns `sync_incident`)
- [x] 6.4 Document, per connector, the residual race-window limitation when the external system has neither partial-update support nor a concurrency primitive (feeds into §12 "documented limitations" runbook material)

## 7. Secret handling boundary

- [x] 7.1 Audit the core's request/response shapes to confirm no field or parameter can carry a credential value (D90, N10)
- [x] 7.2 Add a lint/test rule that fails if a connector's schema-discovery or field-mapping output includes a field whose name/pattern matches known credential markers (token, secret, password, authorization header) unless explicitly allow-listed (D91)
- [x] 7.3 Document the connector-owned credential acquisition pattern (env var / secret manager / restricted file) as guidance for connector authors, referencing HashiCorp Vault as the recommended (not required) option

## 8. REST-only transport

- [x] 8.1 Add an architecture/lint check (or code-review checklist item) confirming no connector holds a direct database driver dependency to an external product (N2)

## 9. Contract test suite for future connectors

- [x] 9.1 Build a reusable connector contract-test suite (JUnit 5 + WireMock) that any new connector implementation can run against its own client to verify compliance with this capability's requirements (D8, D99, D104, D108, D117) before being accepted into the platform
