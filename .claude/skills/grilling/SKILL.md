---
name: grilling
description: Grill the user relentlessly about a plan, decision, or requirement until nothing is silently assumed. Use when the user wants to stress-test their thinking, or uses any 'grill' trigger phrases.
---

Interview the user relentlessly until you reach a shared understanding. Map this as a **design tree**: every decision branches into the decisions that hang off it.

Work the tree in **rounds**. The **frontier** is every decision whose prerequisites are already settled: the questions you can ask _now_ without guessing at answers you haven't heard yet. Ask the whole frontier in one round: number each question and give your recommended answer. Then wait for the user's answers before the next round.

Format a round like so:

```
❓ **Q1** - **<заголовок вопроса>**: <тело вопроса, возможно в несколько абзацев, с вариантами>

➡️ <ваш рекомендуемый ответ>

---

❓ **Q2** - **<заголовок вопроса>**: <тело вопроса, возможно в несколько абзацев, с вариантами>

➡️ <ваш рекомендуемый ответ>
```

Each round the user answers reshapes the tree: settled decisions push the frontier outward and unblock questions that depended on them. Recompute the frontier and ask the next round. A question whose answer depends on another question still open in this round belongs to a _later_ round, not this one.

Finding _facts_ is your job, never the user's. When a frontier question needs a fact from the environment, go get it — Grep and Read for a targeted lookup, an Explore sub-agent when the sweep is genuinely broad. Never ask the user for something the repository already answers. Don't block on it either: a running exploration is an unsettled prerequisite, so only the questions downstream of it wait for the answer; ask the rest of the frontier now. The _decisions_ are the user's: put each to them and wait.

The session is done when the frontier is empty: every branch of the design tree visited, nothing left silently assumed. Do not act on it until the user confirms you have reached a shared understanding.

## In this project

**Conduct the interview in Russian.** Questions, options and recommendations — Russian, matching the documentation this session feeds ([CONTRIBUTING.md](../../../CONTRIBUTING.md)). Keep identifiers, file paths and `F`/`D`/`N` ids as they are.

**The facts are written down; read them before asking.** The authoritative source is [docs/sync-platform-requirements-v2.0.md](../../../docs/sync-platform-requirements-v2.0.md) (`F1`–`F20`, `N1`–`N11`, `D1`–`D122`, cross-referenced). Then: `openspec/specs/` for behavior that already shipped, `openspec/changes/` for what is specified and not yet built, and the `## Status` and `## Conventions` sections of [AGENTS.md](../../../AGENTS.md) — which also list, explicitly, every obligation the platform *knows* it has not discharged. A question whose answer sits in one of those lists is not a question for the user; it is a citation.

**Ground every recommendation in an id.** «➡️ Отложить пару, как D12 и F11» beats an unattributed preference, and it makes the disagreement — when there is one — about the decision rather than about taste.

**The most productive questions here are about failure modes, not features.** The spec's own decisions were almost all won by naming what breaks: a torn write between two commits, a record arriving before the record it points at, both sides changed between two polls, a crash between an external `create` and the row naming it, a rule edit reaching an already-suppressed pair. Ask what happens on the interrupted path, and ask which of the two orderings is recoverable.

**Push the frontier out to the obligations, not just the feature.** Two branches this project has learned to visit every time: which capability owns the piece this work uncovers but does not build (it becomes an "Owed to …" entry in AGENTS.md), and whether the decision is scoped to this change or binds the platform (it becomes a `## Решения` paragraph or a new `D`). Both are `domain-modeling`'s to write down as they settle.
