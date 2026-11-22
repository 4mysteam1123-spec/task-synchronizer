## Purpose

Adds the two revision-history methods D83 names (`listRevisions`, `getAtRevision`) to the connector contract, as the one capability-gated extension of an otherwise closed surface, and fixes the two things about them the core has to be able to rely on without asking which system is behind the connector: the order and identity of a revision, and the fact that a revision's own metadata arrives as native payload rather than as a canonical field the core invented.

This is a delta on an implemented capability rather than a definition inside `initial-load` because the contract surface is closed by the requirement below — "the core SHALL be able to drive that connector through no other method". A capability that called two methods no connector is required to implement would be relying on an extension the contract forbids. `connector-contract` deliberately deferred these methods ("out of scope for this batch, owned elsewhere"); `initial-load` is the capability that first needs them (D84), so it carries the contract change with it. `revision-replay-steady-state` consumes the same two methods later (D109–D116) and adds no further contract surface — which is why `sinceRevision` is part of the signature from the start, rather than a second, later widening of a contract that promises to stay closed.

## MODIFIED Requirements

### Requirement: Uniform connector interface
A connector SHALL implement exactly one contract surface regardless of the external system it bridges: `discoverSchema`, `listChanged(scope, since)`, `get`, `create`, `update(id, patch)`, `delete`, `listIds(scope)`, attachment operations, and `capabilities` (D8). A connector that declares `supportsRevisions = true` SHALL additionally implement `listRevisions(id, sinceRevision?)` and `getAtRevision(id, revision)` (D83) — the only capability-gated part of the surface, and the only methods the core calls conditionally. The core SHALL NOT require a connector-specific extension to this surface to integrate a new system: a method that only one external system needs SHALL NOT be added here, and a system that cannot serve one of the methods above SHALL declare that through `capabilities`, never through a surface of its own.

#### Scenario: New connector implements the standard surface only
- **WHEN** a connector for a new external system is added to the platform
- **THEN** it SHALL expose `discoverSchema`, `listChanged`, `get`, `create`, `update`, `delete`, `listIds`, attachment operations, and `capabilities`, and the core SHALL be able to drive that connector through no other method beyond the two revision methods its own `capabilities` declares

#### Scenario: Core drives any connector identically
- **WHEN** the sync engine executes a poll-and-merge cycle for a flow
- **THEN** it SHALL invoke the connector only through the contract methods, without branching on which external system the connector implements

#### Scenario: Connector declares revision support
- **WHEN** a connector's `capabilities` reports `supportsRevisions = true`
- **THEN** it SHALL implement `listRevisions` and `getAtRevision`, and the core SHALL drive revision-based creation through those two methods alone

#### Scenario: Connector does not declare revision support
- **WHEN** a connector's `capabilities` reports `supportsRevisions = false`, or omits the flag
- **THEN** the core SHALL NOT call `listRevisions` or `getAtRevision` on it, and the connector SHALL NOT be required to implement them

## ADDED Requirements

### Requirement: Revision enumeration is ordered and identified
`listRevisions(id, sinceRevision?)` SHALL return the entity's revisions in chronological order, oldest first, each carrying a revision identifier that is stable across calls and the revision's own change timestamp. The identifier SHALL be treated as opaque by the core — order comes from the returned sequence, never from parsing or comparing identifiers (D98's treatment of connector-supplied tokens, applied to revisions). A connector SHALL NOT return revisions in an order its external system happens to hand back if that order is not chronological (D83, D84).

#### Scenario: History is enumerated for an entity
- **WHEN** the core calls `listRevisions` for an entity of a connector declaring `supportsRevisions = true`
- **THEN** the returned revisions SHALL be ordered oldest-first, and each SHALL carry a stable identifier and the change timestamp the external system records for it

#### Scenario: Identifier is not an ordering key
- **WHEN** a connector's revision identifiers are non-numeric or not monotonically ordered (a hash, a UUID, an opaque token)
- **THEN** that SHALL be a conforming implementation, and the core SHALL derive order from the returned sequence rather than from the identifiers themselves

### Requirement: `sinceRevision` is a filter hint, and an unknown anchor is an error
The optional `sinceRevision` parameter of `listRevisions` SHALL request only revisions after the named one. A connector whose external system can filter server-side SHALL do so; a connector whose system cannot SHALL return the full history rather than failing the call or filtering incorrectly. The core SHALL tolerate either answer and SHALL NOT assume the returned range was narrowed (D83, D110).

A connector SHALL NOT return a range it could not anchor: when `sinceRevision` names a revision the external system does not (or no longer does) hold, the connector SHALL fail the call with a non-transient error naming the entity and that revision, rather than returning the full history as if no anchor had been given, the newest revisions, or an empty list. Those three answers are indistinguishable at the core from legitimate ones — full history reads as "this connector does not filter", an empty list reads as "nothing new since" — and each would silently produce a different wrong outcome for a resumed replay.

#### Scenario: Connector can filter server-side
- **WHEN** the core calls `listRevisions(id, sinceRevision)` on a connector whose external system supports filtering history by revision
- **THEN** the connector SHALL return only revisions after `sinceRevision`, in chronological order

#### Scenario: Connector cannot filter server-side
- **WHEN** the core calls `listRevisions(id, sinceRevision)` on a connector whose external system offers no such filter
- **THEN** the connector SHALL return the entity's full history rather than rejecting the call, and the core SHALL narrow the range itself

#### Scenario: Anchor revision is unknown to the external system
- **WHEN** the core calls `listRevisions(id, sinceRevision)` and the external system does not hold that revision — it was pruned, or never belonged to this entity
- **THEN** the connector SHALL raise a non-transient error naming the entity and the revision, whether or not it filters server-side, and SHALL NOT fall back to returning full history or an empty list

### Requirement: A revision is fetched as full native state
`getAtRevision(id, revision)` SHALL return the entity's complete state as of that revision, in the same native form `get` returns for current state, so that the mapping layer reads a revision through the flow's ordinary `read` expressions with no revision-specific mapping surface (D6, D104). It SHALL NOT return a diff against another revision, and it SHALL NOT canonize.

#### Scenario: Historical state is fetched
- **WHEN** the core calls `getAtRevision` for a revision returned by `listRevisions`
- **THEN** the connector SHALL return that revision's full native representation, in the same shape `get` returns, and the core SHALL map it through the flow's existing `read` expressions

### Requirement: Revision metadata arrives as native payload
Each revision's own metadata — the author of that change and its change date — SHALL be present in the native payload `getAtRevision` returns, alongside that revision's field values. The core SHALL NOT define canonical fields for revision metadata, and a connector SHALL NOT resolve its author to a canonical user identity: both are ordinary native values the analyst maps through the flow's configuration (D85, D104, D100).

#### Scenario: Analyst maps a revision's author
- **WHEN** a flow's mapping configuration declares a field whose `read` expression reads the author recorded on a revision's native payload
- **THEN** the value SHALL be available to that expression exactly as any other native field is, resolved through `$resolveUser()` in the core if the field declares `kind: user`, and the connector SHALL have performed no resolution of its own

#### Scenario: External system exposes no per-revision author
- **WHEN** an external system's revision history records no author for a change
- **THEN** the connector SHALL omit the field rather than substituting a placeholder, and the mapping expression that reads it SHALL produce nothing (D10's "nothing" rather than a JSON null)

### Requirement: A revision that no longer exists is reported, not fabricated
When `getAtRevision` is called with a revision the external system no longer holds — history truncated or purged since it was enumerated — the connector SHALL fail the call with a non-transient connector error naming the entity and revision, rather than returning the nearest surviving revision or the entity's current state. A revision purged from the external system SHALL likewise be absent from `listRevisions` rather than reported with a substitute state (D83).

#### Scenario: Revision was purged between enumeration and fetch
- **WHEN** the core calls `getAtRevision` for a revision the external system has since pruned
- **THEN** the connector SHALL raise a non-transient error identifying the entity and revision, and SHALL NOT substitute another revision's state or the entity's current state
