---
name: domain-modeling
description: Build and sharpen Task Syncronizer's domain model while designing. Use when challenging terminology, editing docs/glossary.md, or recording a design decision (a D-number in the requirements doc, a `## Решения` entry in a change's design.md, or an invariant in AGENTS.md).
---

# Domain Modeling

Actively build and sharpen the project's domain model as you design. This is the *active* discipline: challenging terms, inventing edge-case scenarios, and writing the glossary and the decisions down the moment they crystallise. Merely *reading* a term for vocabulary is not this skill — that's a habit any skill can have. This skill is for when you're changing the model.

**This project already has a decision record, and it is not `docs/adr/`.** Never create one, and never start a parallel ADR numbering next to `D1`–`D122`. Where a crystallised thought goes is decided by its *scope*, per the table below.

## Where a decision goes

| what crystallised | where it goes |
| --- | --- |
| A term, or the Russian/English pair for one | [docs/glossary.md](../../../docs/glossary.md) — see [GLOSSARY-FORMAT.md](./GLOSSARY-FORMAT.md) |
| A decision the whole platform is bound by, that outlives the change making it | a new `D<N>` in [docs/sync-platform-requirements-v2.0.md](../../../docs/sync-platform-requirements-v2.0.md) — see [DECISION-FORMAT.md](./DECISION-FORMAT.md) |
| A decision scoped to one capability | `## Решения` in `openspec/changes/<name>/design.md` |
| An invariant future code must not break, or a rule about *why* the code is shaped this way | the `## Conventions` section of [AGENTS.md](../../../AGENTS.md) |
| An obligation this work uncovered and deliberately does not discharge | the matching "Owed to …" list in [AGENTS.md](../../../AGENTS.md), naming the change that owns it |

Two of these are cheap and two are not. A `## Решения` paragraph and an "Owed to" bullet are ordinary work — write them as they crystallise. A new `D<N>` edits the authoritative spec and bumps its version; a `## Conventions` rule binds every future change. **Propose those two and wait for the user to confirm before writing.**

When a decision is scoped to a change *today* but is plainly platform-wide, say so and let the user choose: `design.md` now with a note that it should be promoted, or a `D` straight away. [openspec/config.yaml](../../../openspec/config.yaml) already requires a proposal to flag a decision not yet in the requirements doc.

Create files lazily: only when there is something to write. `docs/glossary.md` does not exist yet — create it when the first term is resolved, and add a line for it to the docs list in AGENTS.md's project-overview paragraph in the same edit.

## Language

Documentation is **Russian**, per [CONTRIBUTING.md](../../../CONTRIBUTING.md) («Языки документации и кода») and the LANGUAGE block in [openspec/config.yaml](../../../openspec/config.yaml). Everything this skill writes — glossary entries, `D` text, `## Решения` prose — is Russian. Code identifiers, file paths, table and column names stay as they are. AGENTS.md is the one exception: it is English, so keep it English.

Never mix languages within one document. Editing an existing English artifact (the archive, for instance) means continuing in its language.

## During the session

### Challenge against the glossary

When the user uses a term that conflicts with settled language, call it out immediately. The settled language is not only `docs/glossary.md`: §1–2 and §6 of the requirements doc, the `## Conventions` section of AGENTS.md, and the capability names under `openspec/specs/` all fix terms. "Спека определяет «выборку» как X, а вы, похоже, имеете в виду Y. Что из двух?"

### Watch the bilingual seam

Code is English and docs are Russian, so one concept routinely has two names, and drift lives in that seam: `flow`/поток, `side`/сторона, `entity_pair`/пара, `scope`/скоуп, `selection`/выборка, `capability`/способность. When a term surfaces, pin **both** halves. A Russian word with no fixed English counterpart becomes a class name nobody recognises six months later.

### Sharpen fuzzy language

When the user uses vague or overloaded terms, propose a precise canonical term. This project has real live collisions worth catching: "тип сущности" is a label belonging to the flow and never an external system's type; "скоуп" is the descriptor a pass hands a connector, while "выборка" is what the config declares; "конфигурация" is a per-flow document, not deployment settings.

### Discuss concrete scenarios

Stress-test relationships with specific scenarios that probe boundaries. The productive shapes here are the ones the spec keeps rediscovering: a record arriving before the record it points at, both sides changing between two polls, an interruption between an external `create` and the row that names it, a rule edit reaching a pair that is already suppressed.

### Cross-reference with the spec and the code

When the user states how something works, check whether the spec and the code agree — and note that they can disagree with *each other*. AGENTS.md is explicit that where it and the spec differ on domain behavior, the spec wins and AGENTS.md gets corrected. Surface a contradiction rather than picking a side: "D12 рисует `DELETED` достижимым только из `SYNCED`, а обсуждаемый путь ведёт туда из `PENDING`. Что верно?"

Where the spec is known to be wrong, AGENTS.md says so under "Owed by docs/sync-platform-requirements-v2.0.md" — read that list before reporting a contradiction it already records.

### Update the glossary inline

When a term is resolved, write it into `docs/glossary.md` right there. Don't batch them up. The glossary is a glossary and nothing else — no implementation details, no scratch notes, no decisions. Decisions have their own three homes above.
