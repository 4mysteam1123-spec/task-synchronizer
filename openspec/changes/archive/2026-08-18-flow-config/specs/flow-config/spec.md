## Purpose

Defines the per-flow configuration document: where it is stored, the envelope the core itself interprets (the two sides of a flow and its entity types), the registry through which every other capability contributes its own section, and the validating save path and startup validation D11 requires.

## ADDED Requirements

### Requirement: Configuration document is stored on the flow row
A flow's configuration SHALL be persisted as a single JSON document on that flow's row, alongside a version of that document (§8.3). This document SHALL be the single source of truth for the flow's configuration; no part of a flow's configuration SHALL be expressed in code or in a deployment artifact instead (F3).

#### Scenario: Flow configuration is read for processing
- **WHEN** the engine needs any configured aspect of a flow — which connectors serve it, which entity types it synchronizes, or any section contributed by another capability
- **THEN** it SHALL read that aspect from the flow's stored configuration document, and no configured aspect SHALL be obtainable only from code or a deployment artifact

#### Scenario: A flow exists without a configuration document
- **WHEN** a flow row exists but carries no configuration document
- **THEN** that flow SHALL NOT be treated as active, and the engine SHALL NOT schedule work for it

### Requirement: A flow declares exactly two sides, one of which is its own system
A flow's configuration SHALL declare exactly two sides, labelled `A` and `B` — the same labels `entity_pair` uses for its `external_id_a`/`external_id_b` identity (D79) — each naming the connector that serves it. The configuration SHALL designate exactly one of the two as the flow's own system, the other being the external system.

#### Scenario: Configuration declares its two sides
- **WHEN** a flow's configuration document is saved
- **THEN** it SHALL name a connector for side `A` and a connector for side `B`, and SHALL designate exactly one side as the own system

#### Scenario: Configuration declares fewer or more than two sides
- **WHEN** a configuration declares one side, or more than two
- **THEN** validation SHALL reject it — a flow synchronizes exactly one pair of systems (D6, F13)

#### Scenario: Directional configuration resolves against the declared sides
- **WHEN** any configured rule is expressed relative to a direction (for example a skip rule declaring `toOwn` or `toExternal`, D106)
- **THEN** that direction SHALL be resolvable from the flow's own-system designation alone, without inspecting connector implementations or entity data

### Requirement: Entity types are an addressable level of the document
A flow's configuration SHALL address configuration per entity type, so that anything the platform keys by `(flow_id, entity_type, …)` has a corresponding place to be configured. A flow SHALL be able to synchronize more than one entity type (D78).

#### Scenario: Flow synchronizes two entity types with different settings
- **WHEN** a flow synchronizes two entity types and a capability's section is configured differently for each
- **THEN** the configuration SHALL express both without duplicating the flow, and each entity type's section SHALL be addressable independently

### Requirement: Sections are contributed through a schema registry
The configuration document's envelope — the flow level, its sides, and its entity types — SHALL be the only structure the core itself interprets. Every other part of the document SHALL be a section registered by the capability that owns it, together with the schema that section is validated against. A key appearing where the envelope expects a registered section, but matching no registered section, SHALL be rejected rather than ignored.

#### Scenario: Configuration carries a registered section
- **WHEN** a configuration document carries a section registered by a capability
- **THEN** that section SHALL be validated against the schema that capability registered, and the envelope SHALL NOT otherwise interpret its contents

#### Scenario: Configuration carries an unrecognized section
- **WHEN** a configuration document carries a key that matches no registered section
- **THEN** validation SHALL reject the document, naming the unrecognized key, rather than accepting the document and ignoring the key

#### Scenario: Two capabilities each own a section of the same document
- **WHEN** two capabilities each register a section and a single flow configures both
- **THEN** each section SHALL be validated only against its own owner's schema, and neither capability's schema SHALL need to describe the other's section

### Requirement: Saving a configuration validates it as a whole
Saving a flow's configuration SHALL validate the envelope, every registered section against its registered schema, and every mapped native field against both systems' currently discovered schemas, before the document takes effect (D11). The field-existence and writability check SHALL reuse the connector contract's schema-validation entry point rather than reimplementing it. A save SHALL be all-or-nothing: a document that fails any part of validation SHALL NOT be partially persisted.

#### Scenario: Configuration fails validation on save
- **WHEN** an analyst saves a configuration that fails any validation step
- **THEN** the save SHALL be rejected with errors identifying what failed, and the flow's previously stored configuration SHALL remain in effect unchanged

#### Scenario: Configuration references a field absent from a discovered schema
- **WHEN** a saved configuration refers to a native field that does not exist in the corresponding side's currently discovered schema
- **THEN** validation SHALL reject the save, identifying the offending field, before the configuration takes effect

#### Scenario: Multiple violations in one document
- **WHEN** a saved configuration violates more than one rule
- **THEN** validation SHALL report every violation it found, not only the first, so the document can be corrected in one pass

#### Scenario: A side names a connector the deployment does not serve
- **WHEN** a saved configuration names, for one of its sides, a connector no deployed connector answers to
- **THEN** validation SHALL reject the save naming that connector, rather than treating the absent schema as a side that has not discovered yet — no polling would ever supply one, so that side's mapped fields would otherwise go unchecked indefinitely

#### Scenario: A deployed connector has not discovered an entity type yet
- **WHEN** a saved configuration names a deployed connector whose schema for an entity type is not yet known
- **THEN** the mapped-field check SHALL be skipped for that side without rejecting the save, and validation SHALL NOT trigger a discovery against the external system

#### Scenario: A section fails its own registered schema
- **WHEN** a saved configuration contains a section that its owner's registered schema rejects
- **THEN** the mapped-field check SHALL NOT be run over that section's subtree, and the save SHALL be rejected with the schema violation rather than failing in the section owner's field extraction

### Requirement: Stored configurations are revalidated at startup
At service startup, every active flow's stored configuration SHALL be validated by the same rules applied at save time, and any flow whose configuration no longer validates SHALL be reported as invalid (D11).

#### Scenario: Schema drift invalidates a stored configuration
- **WHEN** the service starts with an active flow whose stored configuration refers to a field the external system no longer discovers
- **THEN** startup validation SHALL surface that flow's configuration as invalid, rather than deferring the discovery to that flow's next poll

#### Scenario: One flow's invalid configuration does not block the others
- **WHEN** startup validation finds one flow's configuration invalid while other flows validate successfully
- **THEN** the violation SHALL be reported per flow, and the valid flows SHALL continue to be processed

#### Scenario: Startup validation runs in the deployed service
- **WHEN** the service starts with a database configured
- **THEN** startup validation SHALL run against every stored configuration as part of that startup, and an invalid configuration SHALL be reported without preventing the service from starting

#### Scenario: A flow's configuration is removed while startup validation is running
- **WHEN** a flow listed as active no longer has a stored configuration by the time startup validation reads it
- **THEN** that flow SHALL contribute no validation report, so a report count cannot be read as covering a flow nothing validated

### Requirement: Configuration version advances on every accepted save
Each accepted save of a flow's configuration SHALL advance that flow's stored configuration version, so that a configuration a given decision was made under is identifiable afterwards (§8.3).

#### Scenario: Configuration is saved successfully
- **WHEN** a save passes validation and is persisted
- **THEN** the flow's stored configuration version SHALL differ from the version stored before the save

#### Scenario: Configuration save is rejected
- **WHEN** a save is rejected by validation
- **THEN** the flow's stored configuration version SHALL be unchanged

### Requirement: Configuration never carries secrets
A flow's configuration document SHALL NOT carry credentials of any kind — tokens, passwords, client secrets, or authorization headers. Credentials are obtained by each connector independently and never pass through the core (N10, D90, D91).

#### Scenario: Configuration names the connector that serves a side
- **WHEN** a flow's configuration declares which connector serves a side
- **THEN** it SHALL identify that connector without carrying any credential the connector uses to reach its external system
