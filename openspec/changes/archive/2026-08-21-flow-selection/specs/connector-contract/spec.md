## Purpose

One sentence the contract never said out loud: the `entityType` a connector is handed is the flow's own label, and means nothing to the connector's external system.

The contract already carries the same rule for `scope` ("the core SHALL pass it through without interpreting its contents"). `entityType` runs the other way — the core hands it *down* — and nothing stated that a connector must not hand it onward. The first connector against a system with typed entities read it as a native type code, which is a mistake with no symptom: a stray type on a created entity is accepted, and every later comparison sees a value the flow never mapped.

## MODIFIED Requirements

### Requirement: Explicit, opaque scope parameter

`listChanged` and `listIds` SHALL accept `scope` as an explicit, required parameter carrying a flow-configured JSON fragment (`ScopeDescriptor`). The core SHALL pass `scope` through without interpreting its contents; the connector SHALL be solely responsible for validating and applying it as a filter against the external API (D98).

The `entityType` a connector receives — on `discoverSchema`, and as the type of an `EntityDraft` — SHALL likewise be **opaque to the connector**: it names a selection the flow addresses (`flow-config`, `flow-selection`), not a type, table or category the external system recognizes. A connector SHALL NOT send it to its external system as a native type, SHALL NOT require it to resolve against one, and SHALL NOT derive a default from it for a native field the flow's mapping was responsible for supplying.

A connector MAY use it to distinguish one selection from another — as a key into its own configuration, or in a message — since it is stable per flow and entity type.

#### Scenario: Flow declares multiple named scopes

- **WHEN** a flow configures more than one named scope for an entity type
- **THEN** the core SHALL invoke `listChanged`/`listIds` once per scope, passing each scope's opaque configuration fragment unmodified to the connector

#### Scenario: Core does not interpret scope content

- **WHEN** a scope descriptor is passed to a connector
- **THEN** the core SHALL treat its contents as opaque JSON and SHALL NOT branch its own behavior on any field inside it

#### Scenario: A connector serves a system with typed entities

- **WHEN** a connector whose external system requires a type on creation receives an `EntityDraft`
- **THEN** it SHALL take that type from the draft's mapped values, and SHALL NOT substitute the draft's entity-type label or a default of its own

#### Scenario: An entity type names no type the external system knows

- **WHEN** a connector is asked to discover the schema of an entity type whose label its external system does not recognize
- **THEN** it SHALL report the fields the corresponding selection can address, and SHALL NOT fail on the ground that the label matched no native type
