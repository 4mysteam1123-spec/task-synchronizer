## Purpose

Which records of each side a flow's selection covers, and how that reaches the connector serving that side.

A flow does not synchronize "an entity type" as an external system understands one. It synchronizes a *selection* — a query written in each side's own language — and the key under `entityTypes` names that selection. This capability owns the section that carries those queries, its validation, and its delivery to a connector as the `ScopeDescriptor` the D8 surface already takes (F16, D78, D98).

It is the first half of `multi-scope`, carved out here because a connector against a real multi-type system cannot filter without it. What remains with `multi-scope`: several named scopes per selection, per-scope progress keying beyond the default value already in the key, and re-scoping a live flow.

## ADDED Requirements

### Requirement: A selection is declared per side, in that side's own language

A flow SHALL be able to declare, for each of its entity types, one selection expression per side, through a section registered at the entity-type level (`flow-config`). The core SHALL NOT interpret the contents of a side's expression: a selection is written in the external system's query language, and only the connector serving that side can read it (D98, D104).

The subtrees SHALL be keyed by the side labels the flow's envelope declares (`A`, `B` — D79). A subtree naming a side the envelope does not declare SHALL be rejected by name at save time, not ignored — a selection silently attached to no side is a flow that reads everything while its author believes it reads one project.

A side that declares no selection SHALL mean the whole selection that side offers, which is the behaviour every flow has today.

#### Scenario: An analyst declares a selection for one entity type

- **WHEN** a flow's configuration declares, for an entity type, a selection expression for each of its two sides
- **THEN** the document SHALL be accepted, and each side's expression SHALL be preserved verbatim as authored

#### Scenario: A selection names a side the flow does not declare

- **WHEN** a selection section carries a subtree keyed by a label that is not one of the flow's declared sides
- **THEN** the save SHALL be refused, naming the offending key

#### Scenario: A side declares no selection

- **WHEN** an entity type's selection section omits one side
- **THEN** that side SHALL be read in full, and no error SHALL be raised

### Requirement: The selection reaches the connector as the scope of the D8 surface

The selection declared for a side SHALL be handed to that side's connector as the `ScopeDescriptor` of `listChanged(scope, since, cursor?)` and `listIds(scope, cursor?)`. No new method, parameter or side channel SHALL be added to the connector contract to carry it: `ScopeDescriptor` is defined as the flow configuration fragment, and a second route would be a second thing a connector has to be told about (D8, D98).

A connector SHALL remain free to refuse a selection it cannot honour, and SHALL refuse it rather than widening it (D98): listing everything when the flow asked for a subset synchronizes records the flow never selected.

#### Scenario: A pass reads a side that declared a selection

- **WHEN** a job enumerates a side for an entity type whose configuration declares a selection for that side
- **THEN** the connector SHALL receive that side's expression as the scope, and SHALL NOT receive the other side's

#### Scenario: A connector cannot honour the declared selection

- **WHEN** a connector is handed a selection whose contents it cannot apply
- **THEN** it SHALL raise, naming what it could not honour, and SHALL NOT fall back to enumerating without the selection

### Requirement: An entity type names a selection, never an external type

The key under `entityTypes` SHALL denote a selection this flow addresses. The core SHALL NOT send it to an external system, and SHALL NOT require it to correspond to any type, table or category an external system recognizes (D78).

A selection MAY therefore match records of several external types at once, and a field mapping SHALL describe how one field resolves to canon and back — never how one external type does. Where an external system requires a type on creation, that value SHALL arrive as a mapped field like any other; no connector SHALL supply it from the entity-type key or from a default of its own.

#### Scenario: One selection spans several external types

- **WHEN** a flow declares one entity type whose selection matches records of several types in the external system
- **THEN** those records SHALL be synchronized through that entity type's single set of field mappings, and no per-type mapping SHALL be required

#### Scenario: A creation needs a type the mapping does not supply

- **WHEN** an entity is created on a side whose system requires a type, and the flow's mapping resolves no value for it
- **THEN** the creation SHALL fail naming the unmapped field, and the connector SHALL NOT substitute the entity-type key or a default of its own
