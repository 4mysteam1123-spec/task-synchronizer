## Purpose

States what a key under `entityTypes` denotes. The level itself is unchanged — it stays the addressable level everything keyed by `(flow_id, entity_type, …)` is configured at — but it names a selection this flow addresses, never a type an external system recognizes.

Without that sentence the name invites the opposite reading, and the first connector against a system with more than one kind of record acted on it: the entity-type key was taken for an external type code, and mappings were expected per external type.

## MODIFIED Requirements

### Requirement: Entity types are an addressable level of the document

A flow's configuration SHALL address configuration per entity type, so that anything the platform keys by `(flow_id, entity_type, …)` has a corresponding place to be configured. A flow SHALL be able to synchronize more than one entity type (D78).

A key under `entityTypes` SHALL name a **selection this flow addresses** — a label belonging to the flow. It SHALL NOT be required to correspond to any type, table or category an external system recognizes, and the core SHALL NOT send it to one. Which records a selection covers is declared per side by `flow-selection`, and a selection MAY span several of an external system's own types.

A field mapping under an entity type therefore describes how a *field* resolves to canon and back, not how an external *type* does. Where an external system requires a type on creation, that value arrives as a mapped field like any other.

#### Scenario: Flow synchronizes two entity types with different settings

- **WHEN** a flow synchronizes two entity types and a capability's section is configured differently for each
- **THEN** the configuration SHALL express both without duplicating the flow, and each entity type's section SHALL be addressable independently

#### Scenario: An entity type's key does not name anything in the external system

- **WHEN** a flow declares an entity type under a key no external system recognizes as a type
- **THEN** the document SHALL be accepted, and no validation SHALL require that key to resolve against a connector's discovered types

#### Scenario: One entity type covers several external types

- **WHEN** an entity type's selection covers records of more than one type in an external system
- **THEN** those records SHALL be configured by that entity type's single set of sections, and no per-external-type configuration SHALL be required
