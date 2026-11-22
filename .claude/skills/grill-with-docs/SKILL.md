---
name: grill-with-docs
description: A relentless interview to sharpen a plan or design, which also records the terminology and decisions it settles as it goes.
disable-model-invocation: true
---

# Grill With Docs

Run two skills together for the whole session: call the Skill tool for **`grilling`** and for **`domain-modeling`**, then work under both at once.

`grilling` drives the session: a design tree, worked in rounds, until the frontier is empty. `domain-modeling` is what keeps the result: as each term and each decision settles, it is written to its home — `docs/glossary.md`, a `## Решения` paragraph in the change's `design.md`, a new `D` in the requirements doc, or a Conventions rule / "Owed to …" entry in `AGENTS.md`. Write them **as they crystallise**, mid-interview, not in a batch at the end.

The two are not sequential phases. A term challenged in round 2 is written down in round 2, and its definition is then a settled prerequisite the rest of the tree can rest on.

## What this session produces

The interview is not the deliverable — the artifacts are. In this project that usually means an OpenSpec change: run `openspec-propose` (or `openspec-update-change`, if the change already exists) once the frontier is empty and the user has confirmed the shared understanding. The interview's answers are what make its `## Решения` section real instead of plausible.

Do not start writing code from this session. Its output is agreement plus the documents that record it.
