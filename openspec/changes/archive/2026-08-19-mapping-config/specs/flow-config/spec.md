## Purpose

Extends the section registry so a section owner can also register a rule its JSON Schema cannot express, without adding a second validation entry point.

## MODIFIED Requirements

### Requirement: Sections are contributed through a schema registry
The configuration document's envelope — the flow level, its sides, and its entity types — SHALL be the only structure the core itself interprets. Every other part of the document SHALL be a section registered by the capability that owns it, together with the schema that section is validated against. A key appearing where the envelope expects a registered section, but matching no registered section, SHALL be rejected rather than ignored. A capability MAY additionally register a check of its own section's subtree, run by the same validation path immediately after that subtree satisfies the registered schema, so that a rule a JSON Schema cannot express — a value table's reversibility (D44), a reference from one part of the section to another — is enforced at the same moment and reported the same way as a schema violation.

#### Scenario: Configuration carries a registered section
- **WHEN** a configuration document carries a section registered by a capability
- **THEN** that section SHALL be validated against the schema that capability registered, and the envelope SHALL NOT otherwise interpret its contents

#### Scenario: Configuration carries an unrecognized section
- **WHEN** a configuration document carries a key that matches no registered section
- **THEN** validation SHALL reject the document, naming the unrecognized key, rather than accepting the document and ignoring the key

#### Scenario: Two capabilities each own a section of the same document
- **WHEN** two capabilities each register a section and a single flow configures both
- **THEN** each section SHALL be validated only against its own owner's schema, and neither capability's schema SHALL need to describe the other's section

#### Scenario: A section owner registers a check its schema cannot express
- **WHEN** a section whose owner registered such a check is validated and the subtree satisfies the registered schema
- **THEN** the check SHALL be run over that subtree, and every violation it reports SHALL be attributed to that section and located by a JSON pointer into the document, exactly as a schema violation is

#### Scenario: A section fails its schema and also its owner's check
- **WHEN** a section's subtree fails the registered schema
- **THEN** the owner's check SHALL NOT be run over it, for the same reason the mapped-field extractor is not — the check is written against the shape its schema guarantees

#### Scenario: A section satisfies its schema but fails its owner's check
- **WHEN** a section's subtree satisfies the registered schema and the owner's check reports a violation
- **THEN** that section SHALL still be handed to its own mapped-field extractor, since the shape the extractor relies on is intact — the check's violations and the mapped-field violations SHALL be reported by the same validation pass (D11)

#### Scenario: A registered check itself fails
- **WHEN** a section owner's check throws, or answers with no list of violations at all
- **THEN** the failure SHALL be reported as a violation of that section rather than propagated out of the save path, and startup validation SHALL continue with the remaining flows
