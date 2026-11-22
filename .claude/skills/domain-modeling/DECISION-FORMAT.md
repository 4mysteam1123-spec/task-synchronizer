# Decision Format

This project records decisions in three places, by scope. `docs/adr/` is not one of them and must not be created.

## 1. A platform-wide decision — a `D<N>` in the requirements doc

[docs/sync-platform-requirements-v2.0.md](../../../docs/sync-platform-requirements-v2.0.md) is authoritative: `F` (functional), `N` (non-functional), `D` (design decisions, `D1`–`D122` today). Adding a `D` is three edits in one commit:

1. **The row itself**, in the matching subsection of `## 7. Производные требования` — a two-column table, `| D<N> | текст |`. One row, dense, self-contained: state the decision, then the reason it isn't the obvious alternative. Cross-reference by id (`см. D34`) — traceability across the doc is the point of the numbering.
2. **A changelog entry** at the top of the doc, under a `### Изменения в <version>` heading: `- **D<N>** — добавлен: …`. The verbs in use are `добавлен`, `изменён`, `уточнён`, `переформулирован`, `приведён в соответствие с <id>`. An entry that changes an existing `D` says what was true before and why it stopped being true.
3. **The version**, bumped in the `**Версия X.Y**` line — minor bump, and a one-or-two-sentence paragraph under the changelog heading saying what this version reconciles.

**Numbering is append-only.** Scan the doc for the highest `D` and increment. Never reuse a number and never renumber: withdrawn requirements are listed in §7.9 and their numbers stay retired.

An entry is worth a `D` when it is hard to reverse, would surprise a reader who found only the code, and resolved a real trade-off. It is *not* worth one when it only concerns a single capability — that belongs in `design.md` below.

## 2. A decision scoped to one capability — `## Решения` in a change's design.md

`openspec/changes/<name>/design.md` carries `## Контекст`, `## Цели / Не-цели`, `## Решения`. A `## Решения` entry is a **bolded claim sentence, then the prose that earns it**:

```md
**Ключ сопоставления — нормализованные email или login, а не более размытое сопоставление идентичности.** <почему именно так, что наблюдалось, какой отказ это предотвращает>. Рассмотренная альтернатива: <…> — отвергнута, поскольку <…>.
```

Two properties make these useful and both are load-bearing: the rejected alternative is named with the reason it lost, and the reason is grounded in an observed failure mode rather than a preference. Cite the `F`/`D`/`N` ids the decision rests on — [openspec/config.yaml](../../../openspec/config.yaml) requires a proposal to cite its source id or flag the decision as new to the requirements doc.

## 3. An invariant future code must not break — AGENTS.md `## Conventions`

When the decision constrains how code is *written* rather than what the platform does, it goes in the `## Conventions` bullet list of [AGENTS.md](../../../AGENTS.md), in that file's own voice: a bolded rule, then why the alternative is wrong, in English. These are read before every change, so each one must earn its line.

An obligation that is *deliberately not discharged* goes to the matching "Owed to …" list instead, naming the change that owns it. That is how this project avoids leaving open questions in a task list nobody rereads.

## When to record nothing

If it is easy to reverse, you'll just reverse it. If it isn't surprising, nobody will wonder why. If there was no real alternative, there is nothing to record beyond "we did the obvious thing." Recording those costs more than it saves — the requirements doc is read end to end, and a row that carries no trade-off dilutes the ones that do.
