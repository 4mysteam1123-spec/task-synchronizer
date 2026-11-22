# Glossary Format

The glossary lives at `docs/glossary.md`, alongside the rest of the supporting docs. It does not exist yet — create it when the first term is resolved, and add it to the docs list in AGENTS.md's project-overview paragraph in the same edit.

It is a **glossary and nothing else**: no implementation details, no spec, no scratch pad. Decisions have their own homes ([DECISION-FORMAT.md](./DECISION-FORMAT.md)).

## Structure

Written in Russian, per CONTRIBUTING.md. Each term carries its **English counterpart** — the name the same concept has in code — because that seam is where this project's terminology actually drifts.

```md
# Глоссарий

Термины предметной области платформы. Нормативные формулировки — в [спеке](sync-platform-requirements-v2.0.md); здесь только значения слов.

## Поток и конфигурация

**Поток** (`flow`):
Настроенный контур синхронизации между двумя сторонами, со своим документом конфигурации и своим advisory lock.
_Избегать_: интеграция, связка, канал

**Сторона** (`side`, `A`/`B`):
Одна из двух систем потока; одна из них назначена собственной (D79).
_Избегать_: система-источник, конец

**Выборка** (`selection`):
Ярлык, принадлежащий потоку, — адресуемый уровень, по которому ключуются `entity_pair`, `load_progress` и `watermark`. Не имя типа во внешней системе (D78).
_Избегать_: тип сущности, `entityType`, тип записи
```

## Rules

- **Be opinionated.** When several words exist for one concept, pick one and list the rest under `_Избегать_`. Half this file's value is the list of words *not* to use.
- **Pin both halves.** The Russian term and the identifier used in code, in backticks. A term with no code counterpart yet says so.
- **Keep definitions tight.** One or two sentences. Define what it IS, not what it does. Cite the `D`/`F` id where one fixes the term, but do not restate the requirement — the glossary is not a second copy of the spec.
- **Only terms specific to this domain.** General programming concepts (timeout, retry, идемпотентность) do not belong even though the project uses them constantly. Ask: is this a concept unique to this platform, or a general one? Only the former.
- **Group under subheadings** when clusters emerge — поток и конфигурация, канон и сопоставление, коннектор, жизненный цикл пары. A flat list is fine while the file is small.
- **OpenSpec process terms are already fixed** in CONTRIBUTING.md («способность (capability)», «изменение (change)», …). Do not duplicate them here; link to that section instead.

## On multi-context repos

The upstream form of this skill supports a `CONTEXT-MAP.md` splitting a repo into several bounded contexts. This repo is a single context with a capability-based decomposition already recorded in `openspec/specs/`. **Do not introduce a context map** — it would be a second, competing decomposition of the same system.
