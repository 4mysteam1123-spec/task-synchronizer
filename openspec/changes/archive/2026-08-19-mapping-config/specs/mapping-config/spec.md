## Purpose

Defines the per-flow JSON mapping configuration an analyst authors — field-kind typing, JSONata-based read/write transforms, directional (asymmetric) mapping and skip rules, and the core's built-in resolve functions for enums, users, and cross-flow lookups.

## ADDED Requirements

### Requirement: Field-kind declaration and built-in resolve functions
Every mapped field in a flow's mapping configuration SHALL declare exactly one `kind`: `scalar`, `enum`, `user`, `crossFlowLookup`, `attachmentRef`, or `link`. The core SHALL register one built-in JSONata function per resolution-bearing kind (`$mapEnum()` for `enum`, `$resolveUser()` for `user`, `$lookup()` for `crossFlowLookup`) so that resolution logic is implemented once in the core and invoked from a flow's `read`/`write` expressions, rather than reimplemented per flow (D100).

#### Scenario: Field declares an unrecognized kind
- **WHEN** a mapping configuration declares a field with a `kind` value other than `scalar`, `enum`, `user`, `crossFlowLookup`, `attachmentRef`, or `link`
- **THEN** configuration validation SHALL reject the field before the flow is activated

#### Scenario: Two flows both map an enum field
- **WHEN** two independent flows each map a field of `kind: enum`
- **THEN** both flows' `read`/`write` expressions SHALL invoke the same core-registered `$mapEnum()` function, and neither flow's configuration SHALL contain its own enum-resolution logic outside the declared `enumMap`

### Requirement: Scalar field mapping
A field of `kind: scalar` SHALL map an external representation to a canonical field via a direct value expression, without a translation table and without entity resolution (D100).

#### Scenario: Scalar field value passes through
- **WHEN** a `kind: scalar` field's `read` expression is evaluated against a native external representation (e.g. a task title string)
- **THEN** the resulting canonical field value SHALL be the value produced by the expression, with no lookup against a translation table or resolution registry

### Requirement: Enum field mapping via configured translation table
Translation tables (`enumMap`) SHALL be declared as named tables belonging to one side of a flow, not inline on an individual field; a field of `kind: enum` SHALL reference the table it uses by name and declare an `onUnmapped` policy for values absent from it. Resolution SHALL be performed through `$mapEnum()` (D100, D45). A named table SHALL map distinct native values to distinct canonical values, because the same table is traversed in reverse to produce a native value on write — a table that collapses two native values into one canonical value has no unambiguous reverse and would break the reversibility invariant (D44).

#### Scenario: Native status value is in the translation table
- **WHEN** an external system's native status value is present as a key in the named table the field references
- **THEN** `$mapEnum()` SHALL resolve it to the corresponding canonical enum value declared in that table

#### Scenario: Native status value is absent from the translation table
- **WHEN** an external system returns a status value not present in the referenced table and the field's `onUnmapped.policy` is `incident`
- **THEN** the field SHALL NOT be silently defaulted, and the configured unmapped-value handling SHALL be triggered instead

#### Scenario: Two fields on one side use the same translation table
- **WHEN** two mapped fields of the same side translate through the same value set
- **THEN** both SHALL reference one named table, and correcting that table SHALL take effect for both fields without being edited twice

#### Scenario: Table is not reversible
- **WHEN** a named table maps two distinct native values to the same canonical value
- **THEN** configuration validation SHALL reject it, since the reverse direction used on write cannot choose between them (D44)

#### Scenario: Field references a table that does not exist
- **WHEN** a field of `kind: enum` names a table that its side does not declare
- **THEN** configuration validation SHALL reject the field, naming the missing table

### Requirement: User field mapping via identity resolution
A field of `kind: user` SHALL resolve a native user identifier to an internal user identity through `$resolveUser()`, and SHALL declare a policy for the case where no matching user identity is found (D100). `$resolveUser()` SHALL resolve in both directions — native identifier to internal identity for the read channel, internal identity back to native identifier for the write channel — because a mapped field's two channels start from different values (D105). The reverse direction SHALL be requested the same way `$mapEnum()`'s is, so one identity registry serves both channels of a field.

#### Scenario: User field resolves through the built-in function
- **WHEN** a `kind: user` field's `read` expression is evaluated against a native user identifier
- **THEN** resolution SHALL be performed by `$resolveUser()`, and the mapping configuration SHALL NOT contain its own user-matching logic

#### Scenario: User field is written back to an external system
- **WHEN** a `kind: user` field's `write` expression is evaluated against the canonical user identity
- **THEN** `$resolveUser()` SHALL produce the native identifier that external system knows the user by, and SHALL NOT attempt to match the canonical identity as if it were a native identifier

#### Scenario: No native identifier is recorded for a canonical identity
- **WHEN** a `kind: user` field is written for a canonical identity the registry records no native identifier for
- **THEN** the field's `onUnmapped` policy SHALL fire exactly as it does on the read channel (D26)

### Requirement: Link field mapping declares cardinality
A field of `kind: link` SHALL declare a `cardinality` of `one` or `many`, distinct from and independent of entity-pair identity (D100).

#### Scenario: Single-valued link field
- **WHEN** a field of `kind: link, cardinality: one` (e.g. a parent reference) is mapped
- **THEN** its configuration SHALL resolve to a single canonical link value, not a collection

#### Scenario: Multi-valued link field
- **WHEN** a field of `kind: link, cardinality: many` (e.g. related-tasks or labels) is mapped
- **THEN** its configuration SHALL resolve to a collection of canonical link values

### Requirement: Attachment-reference field mapping
A field of `kind: attachmentRef` SHALL carry lightweight attachment references (external identifier, filename, content type) in the canonical `fields` bag; the attachment's binary content SHALL be transferred through the platform's separate attachment channel, not through this field (D100).

#### Scenario: Attachment metadata is mapped without embedding content
- **WHEN** a `kind: attachmentRef` field's `read` expression is evaluated against a native attachment list
- **THEN** the resulting canonical value SHALL contain reference metadata (e.g. external id, filename, content type) and SHALL NOT contain the attachment's binary content inline

### Requirement: Cross-flow-lookup field mapping
A field of `kind: crossFlowLookup` SHALL declare the source flow, source entity type, source field path, and the join used to locate the source entity pair. Its canonical value comes from the source flow's persisted snapshot, so the field SHALL NOT declare a `read` expression against either of its own flow's sides, and no configuration of it SHALL produce a write back to the source flow (D94). It is *not* a `direction: readOnly` field: the recomputed value is materialized into this flow's own target side, overwriting a manual edit made there (D103), and MAY therefore declare a `write` expression for that side (D100).

#### Scenario: crossFlowLookup field configuration
- **WHEN** a field of `kind: crossFlowLookup` is declared in a flow's mapping configuration
- **THEN** its configuration SHALL identify a source flow, source entity type, source field path, and join condition, and SHALL NOT declare a `read` expression against either of its own flow's sides

#### Scenario: Configuration attempts to write back to the source flow
- **WHEN** a configuration would cause a `kind: crossFlowLookup` field to create, modify, or delete an entity in the source flow
- **THEN** validation SHALL reject it — the lookup is one-directional by construction (D94)

#### Scenario: Record references no source entity at all
- **WHEN** a record's join evaluates to nothing, so it names no entity of the source flow
- **THEN** the field SHALL produce no value rather than deferring, since there is no source pair on its way to wait for (D93)

#### Scenario: Same lookup expressed as a field kind and as a function call
- **WHEN** the same cross-flow value is declared as a `kind: crossFlowLookup` field and as a `$lookup()` call inside an ordinary expression
- **THEN** both SHALL answer identically for an absent join and for a source that is not ready, so the outcome does not depend on how the analyst spelled the lookup

### Requirement: Directional read/write mapping expressions
A mapped field SHALL be able to declare separate `read` (external representation to canon) and `write` (canon to external representation) JSONata expressions instead of a single symmetric expression. A field whose inverse transform is not derivable — an aggregating or formatting transform such as concatenating multiple source fields into one canonical field — SHALL be marked `direction: readOnly` and SHALL be excluded from every write operation. `direction: readOnly` removes the field's write channel entirely: the value enters the canonical model and is written to no side of the flow, remaining available to skip rules and to other fields' expressions (F4). This is distinct from `kind: crossFlowLookup`, which is read-only only with respect to its source flow and is materialized into this flow's target side (D105, D94, D103).

#### Scenario: Field with a direct, reversible mapping
- **WHEN** a mapped field's native representation and canonical representation correspond one-to-one
- **THEN** a single expression MAY be used for both `read` and `write`, without requiring the field to declare them separately

#### Scenario: Field with a non-reversible aggregating transform
- **WHEN** a mapped field's `read` expression combines multiple native fields into one canonical value (e.g. concatenating first and last name into a display name) and no inverse expression is declared
- **THEN** the field SHALL be marked `direction: readOnly`, and the mapping engine SHALL NOT attempt to write a value for it back to any external system

#### Scenario: readOnly field's counterpart is manually edited in an external system
- **WHEN** a value corresponding to a `direction: readOnly` field is edited directly in either external system
- **THEN** that edit SHALL NOT be treated as a canonical change and SHALL NOT be overwritten, since the field has no write channel on any side

### Requirement: Directional skip-record rules
A skip-record condition declared in flow configuration SHALL accept an optional `appliesTo` parameter with value `bothDirections`, `toOwn`, or `toExternal`, defaulting to `bothDirections`. This SHALL allow record creation/writing to be suppressed in one direction only while inbound changes to an already-existing pair continue to be accepted (D106).

#### Scenario: Skip rule blocks external creation but not inbound updates
- **WHEN** a skip condition with `appliesTo: toExternal` matches a record that does not yet have an entity pair in the external system
- **THEN** creation of that record in the external system SHALL be suppressed, while incoming changes from the external system for an already-existing pair of the same flow SHALL continue to be processed normally

#### Scenario: Skip condition no longer matches
- **WHEN** a record previously matching a directional skip condition changes such that the condition no longer matches (e.g. status changes from draft to an eligible value)
- **THEN** the suppressed operation SHALL proceed on the next sync cycle without requiring manual intervention

#### Scenario: Default appliesTo is bothDirections
- **WHEN** a skip-record condition is declared without an explicit `appliesTo` parameter
- **THEN** the condition SHALL apply to both sync directions equally

#### Scenario: Condition depends on a source flow that is still loading
- **WHEN** a skip condition cannot be evaluated because a source flow has not produced a value yet (D93)
- **THEN** the condition SHALL NOT be treated as matching, and no incident SHALL be raised — the state resolves itself when the source finishes loading

#### Scenario: Condition depends on a value or user nobody has mapped
- **WHEN** a skip condition cannot be evaluated because a translation table or the identity registry has no entry for a value (D70, D26)
- **THEN** the condition SHALL NOT be treated as matching, and the decision SHALL carry an incident — a rule that quietly stops applying to the very records it was written about is not a safe default

#### Scenario: Condition fails on one record's data
- **WHEN** evaluating a skip condition fails for a particular record (for example a numeric operation over a value that is not a number)
- **THEN** the failure SHALL be reported as part of the decision rather than propagated as an exception, so one record cannot fail the flow's cycle

### Requirement: readOnly fields are excluded from create as well as update
A field marked `direction: readOnly` SHALL be excluded from the `create` payload exactly as it is from `update`. "Read-only" is a property of the field's write channel, not of whether a value happens to be computable at a given moment, so the absence of a snapshot at creation time does not make `create` an exception (D105, D118).

#### Scenario: New entity pair is created with a readOnly field mapped
- **WHEN** a new entity pair is created for a flow that maps a `direction: readOnly` field
- **THEN** the `create` payload SHALL NOT include a value for that field

#### Scenario: readOnly field is never written on any later cycle either
- **WHEN** a flow with a mapped `direction: readOnly` field runs any number of sync cycles after the pair exists
- **THEN** no `create` or `update` on any side SHALL ever carry a value for that field

### Requirement: crossFlowLookup values are delivered after the pair exists
A field of `kind: crossFlowLookup` SHALL be excluded from the `create` payload, because its value is produced by a recalculation that runs against an existing entity pair and no such value exists at creation time. Its value SHALL reach the target system through the first `update` performed after the pair exists (D118).

#### Scenario: New entity pair is created with a crossFlowLookup field mapped
- **WHEN** a new entity pair is created for a flow that maps a `kind: crossFlowLookup` field
- **THEN** the `create` payload SHALL NOT include a value for that field

#### Scenario: crossFlowLookup field arrives after pair creation
- **WHEN** an entity pair with a mapped `kind: crossFlowLookup` field is newly created and the lookup's first recalculation subsequently runs
- **THEN** the lookup's value SHALL be delivered to the target system through the first `update` after creation, not as part of the original `create` payload

### Requirement: An explicitly cleared value is distinguished from an absent one
Evaluating a mapped field SHALL distinguish an expression that produced nothing from an expression that produced a JSON null. Nothing means the field is not present in this record, which is how a vanished field reads and is deliberately not propagated (D10); a JSON null means the external system holds an explicitly empty value, which SHALL be carried into the canon and onward like any other value.

#### Scenario: External system clears a mapped field
- **WHEN** an external system returns a mapped field explicitly set to null
- **THEN** the mapping SHALL produce that null as the field's value, so the clearing propagates to the canon and to the other system

#### Scenario: External system stops returning a mapped field
- **WHEN** an external system's record no longer contains a mapped field at all
- **THEN** the mapping SHALL produce no value for it, and the vanished-field policy (D10) SHALL decide what happens next

#### Scenario: Cleared value reaches a resolve function
- **WHEN** an explicitly null native value is passed to `$mapEnum()` or `$resolveUser()`
- **THEN** the null SHALL be propagated rather than reported as unmapped, since no table entry or identity mapping could ever resolve it

### Requirement: Expressions and durations are validated when the document is saved
Every JSONata expression a flow's mapping configuration declares — `read`, `write`, `joinBy`, and a skip rule's `condition` — SHALL be compiled when the document is saved, and every declared `recalcInterval` SHALL be parsed then, with a failure of either reported as a configuration violation of the section that declared it (D11). Neither is expressible in JSON Schema, and an expression is otherwise first compiled inside a sync cycle, where the fault is a repeated runtime failure of the whole flow rather than a correction its author can make.

#### Scenario: Saved expression does not compile
- **WHEN** an analyst saves a mapping configuration containing a `read`, `write`, `joinBy` or skip-rule `condition` that is not a valid expression
- **THEN** the save SHALL be rejected, naming the offending expression's location in the document

#### Scenario: Saved recalculation interval is not a duration the platform can measure
- **WHEN** an analyst saves a `kind: crossFlowLookup` field whose `recalcInterval` is a calendar-based ISO-8601 duration such as `P15M`
- **THEN** the save SHALL be rejected, rather than the flow failing when the mapping is first built

#### Scenario: A document carries both a rule violation and a mapped-field violation
- **WHEN** a saved document contains both a fault only the section's own rules can detect and a native field the external system does not have
- **THEN** validation SHALL report both, so the document is corrected in one pass rather than one save at a time (D11)

### Requirement: Analyst-authored JSON as single source of truth
A flow's field mapping SHALL be authored entirely as JSON configuration by an analyst. This configuration SHALL be the single source of truth for how a flow maps fields; no mapping logic for a specific flow SHALL be expressed in code (F3).

#### Scenario: New field mapping is added to a flow
- **WHEN** an analyst adds a new field mapping to an active flow
- **THEN** the change SHALL be expressible entirely as a configuration edit, without requiring a code change or redeploy of the sync engine

### Requirement: Mapped fields validated against live schemas at save time
The mapped native fields a flow's mapping declares SHALL be validated against the current discovered schemas of both systems whenever that flow's configuration is saved (D11). This capability SHALL supply those mapped fields to that validation rather than running a validation pass of its own, and the field-existence and writability check SHALL reuse `connector-contract`'s schema-validation entry point rather than reimplementing "the external system has this field". Startup coverage of this half of D11 is deliberately out of scope: the discovered schemas available to validation live in a cache filled by the flows' own polling, so at startup there is generally nothing to check a mapped field against. A field that vanished while the service was down is therefore caught by that flow's next poll through the vanished-field policy (D10), not by startup validation, until `connector-contract` persists a last-discovered schema across restarts.

#### Scenario: Configuration references a field absent from either schema
- **WHEN** an analyst saves a mapping configuration referencing a field that does not exist in either system's currently discovered schema
- **THEN** validation SHALL reject the save with an error identifying the offending field, before the configuration takes effect

#### Scenario: Startup validation runs before any schema has been discovered
- **WHEN** the service starts and validates a stored configuration whose connector has no discovered schema cached yet
- **THEN** the mapped-field check SHALL be skipped for that flow rather than reporting its mapped fields as absent, and the configuration SHALL NOT be marked invalid on that basis

### Requirement: Intermediate business logic for transforms and conditional skipping
The mapping configuration layer SHALL support intermediate business logic between an external representation and the canonical model: value transforms (via JSONata `read`/`write` expressions) and conditional record-skipping (via skip-record conditions) (F4).

#### Scenario: Value transform applied during mapping
- **WHEN** a field's `read` or `write` expression contains a JSONata transform beyond a direct field reference (e.g. a string concatenation or conditional expression)
- **THEN** the mapping engine SHALL evaluate that transform as part of producing the canonical or native value

#### Scenario: Record skipped by configured condition
- **WHEN** a flow's skip-record condition evaluates to true for a given record
- **THEN** that record SHALL NOT be created or updated for the applicable direction(s), without requiring a code change to express the condition

### Requirement: Dynamic custom fields mappable at runtime
A field discovered at runtime through connector schema discovery SHALL be usable in mapping configuration without requiring a mapping-config schema change or a code change for that field to become configurable (F5).

#### Scenario: Newly discovered custom field is added to a mapping
- **WHEN** a connector's schema discovery surfaces a custom field not previously known to a flow
- **THEN** an analyst SHALL be able to add a mapping for that field using the same `kind`-based configuration mechanism used for any other field, without a mapping-config format change
