## Purpose

A link field gains the one attribute that makes its value resolvable: the entity type it points at.

A link's value is another record's identifier on the side it was read from, and turning it into the identifier its counterpart carries is a lookup of `entity_pair` by flow, entity type and side — F13's identity is unique per those three, not per flow alone. Without the entity type a link cannot be resolved at all, and the only thing left to write is the source system's own id: a reference to whatever happens to carry that id in the target system, or to nothing. `initial-load` is the first capability that writes links, so it carries the amendment.

## MODIFIED Requirements

### Requirement: Link field mapping declares cardinality
A field of `kind: link` SHALL declare a `cardinality` of `one` or `many`, distinct from and independent of entity-pair identity (D100), and a `targetEntityType` naming the entity type its targets belong to. No other kind may declare either attribute.

`targetEntityType` is what makes a link's target resolvable to the counterpart it names: identity is unique per flow, entity type and side (F13), so a target id alone selects no pair. It is checked for presence and shape when the document is saved; that it names an entity type the flow declares is deliberately not checked, because a section check sees its own subtree and not the envelope around it (D11) — a link naming an entity type the flow does not load then resolves to nothing and defers, exactly as a link to a record that has not been loaded yet does.

#### Scenario: Single-valued link field
- **WHEN** a field of `kind: link, cardinality: one` (e.g. a parent reference) is mapped
- **THEN** its configuration SHALL resolve to a single canonical link value, not a collection

#### Scenario: Multi-valued link field
- **WHEN** a field of `kind: link, cardinality: many` (e.g. related-tasks or labels) is mapped
- **THEN** its configuration SHALL resolve to a collection of canonical link values

#### Scenario: A link field declares no target entity type
- **WHEN** a `kind: link` field is saved without `targetEntityType`
- **THEN** the save SHALL be rejected as a violation of the `mappings` section — the field could otherwise only be written as the source system's id for a record the target system knows under another

#### Scenario: A field that is not a link declares a target entity type
- **WHEN** a field of any other kind declares `targetEntityType`
- **THEN** the save SHALL be rejected: nothing reads it there, and it would read as a link that is not one
