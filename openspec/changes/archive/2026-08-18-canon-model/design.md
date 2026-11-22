## Context

This is the first capability in the platform (see `docs/sync-platform-requirements-v2.0.md` §13, "first steps": fix the connector contract and `entity_pair` schema before writing code). Every other capability depends on the shapes defined here. The requirements doc explicitly defers designing the canon speculatively: it is not to be generalized beyond real data from a second system, and only validated as genuinely general once a third system is integrated (D50) — this design intentionally does not attempt to anticipate every future connector's needs, and expects revision once real connectors exist.

## Goals / Non-Goals

**Goals:**
- A minimal, stable vocabulary (`id`, `type`, `updated_at`, `deleted`, `links`, `fields`) that lets the engine make decisions without knowing which external system produced the data.
- A hashing scheme stable enough that structurally-equal entities always hash equal, regardless of serialization order.
- A versioning story that lets the canon evolve without silently corrupting historical snapshots.

**Non-Goals:**
- Modeling "a task" or "an issue" in general — the canon only carries what the engine decides on (D49), not a complete domain model of any tracker.
- Designing for a third or fourth connector before a second one exists with real data (D50).
- Defining the mapping-config `kind` system (`scalar`, `enum`, `user`, `link`, etc.) — that belongs to the `mapping-config` capability, which consumes this model's field-inclusion contract but owns its own typing rules.

## Decisions

**RFC 8785 (JCS) over default Jackson serialization for hashing.** Plain Jackson's key ordering is not guaranteed stable across JVM versions, dependency upgrades, or even map implementations. An unstable hash turns every such change into a storm of false conflicts (see requirements doc §11 risk table: "Нестабильное хеширование → шторм ложных конфликтов", rated as reputation-critical). RFC 8785 defines a canonical, deterministic serialization specifically for this purpose; the `java-json-canonicalization` library (Apache 2.0) implements it. Alternative considered: hand-rolled sorted-key serialization — rejected because it would need to reinvent RFC 8785's edge cases (number formatting, escaping) without the ecosystem validation the RFC has.

**Snapshot-based echo detection instead of an "author of change" field.** Pull-based polling cannot reliably distinguish "external system's own actor made this change" from "our own last write, now visible on read" using metadata alone (D1: the author field is untrustworthy on pull). Comparing against the last-agreed snapshot is the only mechanism that works transport-agnostically.

**Reversibility as a CI-enforced invariant, not a code-review convention.** Manual review cannot catch every edge case a `kind`-specific transform might mishandle (e.g. an enum table missing a reverse entry, a user-resolution edge case). A generative test (jqwik) that round-trips arbitrary generated canonical values catches this mechanically, at the cost of needing generators per field `kind` — accepted because the alternative (silent one-way mapping bugs surfacing as data loss in production) is far more expensive.

## Risks / Trade-offs

- **Canon migration invalidates historical snapshots** → mitigated by D47 (version stamped per snapshot) + D48 (rebase with mandatory dry run) — see requirements doc §11: "Миграция канона обесценивает снапшоты" is called out as capable of producing "десятки тысяч ложных конфликтов за проход" without this pair of decisions.
- **Reversibility tests only catch what the generators cover** — a `kind`-specific edge case with no generator support (e.g. a locale-sensitive scalar transform) can still slip through. Mitigation is process, not code: any new field `kind` introduced by `mapping-config` must ship a matching generator.
- **Skip-and-warn on vanished fields is silent by default** — an administrator removing a custom field will not block the sync, which is intentional (availability over strictness), but means the warning channel (observability/alerting, out of this capability's scope) must actually be watched for this signal to have value.
