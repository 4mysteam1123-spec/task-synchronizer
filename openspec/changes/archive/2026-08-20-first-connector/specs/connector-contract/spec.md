## Purpose

Adds deletion to the set of things a connector may declare it cannot do, and makes the compliance suite usable from the modules it exists for.

Both are deltas on an implemented capability rather than definitions inside `first-connector`, and for the same reason `initial-load` carried the revision methods here: the connector contract is closed by its own requirement, and a capability that quietly held a connector to a different standard would be relying on an extension the contract forbids.

They surfaced together, because `sfera-tasks-connector` is the first connector outside `core`'s own test sources and the first whose external system cannot delete. Neither is a change of intent — `connector-contract` already states that "a system that cannot serve one of the methods SHALL declare that through `capabilities`, never through a surface of its own", and already documents extending the suite from a `connectors:*` module. What is added is the declaration that sentence presupposes, and what is fixed is that the documented usage could not compile.

## MODIFIED Requirements

### Requirement: Declared capabilities

A connector SHALL declare what its external system can do through `capabilities`, so the core decides how to drive it rather than discovering the answer by failing against it (D8). The declaration SHALL cover partial-update support and its concurrency guard (D108), the ordering guarantee of its pagination (D119), whether the system keeps a per-entity revision history (D83), and **whether the system offers deletion at all** (F9, §12).

Every flag SHALL default to the answer that is safe for *any* external system, so a connector that forgets one gets conservative behavior rather than behavior that happened to suit its author's system. Deletion is the single exception, and deliberately: `delete` is a required method of the contract surface rather than an optional extra, so the deletion flag records an *exception* to the contract and defaults to "served". A default of "not served" would silently exempt every connector — including every one written before this flag existed — from the idempotent-delete requirement below, which is the opposite of what a conservative default is for.

A connector declaring that its system serves no deletion SHALL raise a non-transient connector failure from `delete`, naming the limitation, and SHALL NOT report success for an operation that did not happen. The shortfall SHALL be derivable from the declaration as documentation text (§12), so that a connector whose system later gains deletion stops claiming the limitation on the same commit it stops having it.

#### Scenario: A system that cannot delete

- **WHEN** a connector declares that its external system serves no deletion, and `delete` is called on it
- **THEN** it SHALL raise a non-transient connector failure naming the limitation, SHALL issue no request claiming a deletion, and its declared limitations SHALL include that shortfall in the documentation text derived from `capabilities`

#### Scenario: A connector that declares nothing about deletion

- **WHEN** a connector's `capabilities` omits the deletion flag
- **THEN** the connector SHALL be held to serving deletion, so that the requirement is never waived by silence

### Requirement: Connector compliance suite

The platform SHALL ship a reusable compliance suite that every connector runs against its own implementation, over its own transport, before it is accepted (D8, D90, D99, D104, D117). The contract is mostly prohibitions, and a prohibition that only lives in prose is one every new connector re-litigates.

The suite SHALL be usable from a `connectors:*` module — that is, from a package other than the core's own — since that is the only place a connector exists. Every type a conforming subclass must construct or return SHALL therefore be visible to it.

The suite SHALL check a connector against the capabilities it declared rather than against a single fixed expectation, wherever the contract itself branches on a declaration: a connector that declares it cannot patch is checked for the write path D108 sanctions for it, a connector that declares no revision history is not asked for one, and a connector that declares its system serves no deletion is checked for the refusal and for the documented limitation instead of for idempotent deletion. A connector SHALL NOT be able to opt out of a check without opting into the corresponding declaration, and the declaration SHALL be what its documented limitations are derived from.

#### Scenario: A connector module extends the suite

- **WHEN** a connector in its own module and its own package extends the compliance suite and supplies the connector under test and the requests it issued
- **THEN** it SHALL compile and run, with no check overridden, skipped or weakened

#### Scenario: A check the contract itself makes conditional

- **WHEN** the suite reaches a check whose expected behavior depends on a declared capability
- **THEN** it SHALL apply the behavior that declaration implies, and a connector SHALL fail the suite for acting against its own declaration — never for declaring a shortfall the contract permits it to declare
