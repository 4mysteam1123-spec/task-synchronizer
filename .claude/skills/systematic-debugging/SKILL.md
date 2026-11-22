---
name: systematic-debugging
description: Four-phase root-cause investigation before proposing any fix. Use for any bug, test failure, or unexpected behavior — especially under time pressure, where guessing is tempting.
---

# Systematic Debugging

## The Iron Law

```
NO FIXES WITHOUT ROOT-CAUSE INVESTIGATION FIRST
```

Random fixes waste time and mask the real problem. This applies especially when under pressure to "just patch it" — systematic investigation is faster than guess-and-check thrashing, not slower.

## Phase 1 — Root cause investigation

1. Read the full error/stack trace — don't skip past it, it often names the exact problem.
2. Reproduce it reliably. Can't reproduce? Gather more data before guessing.
3. Check what changed recently (`git diff`, `git log`) — new dependency, config, migration.
4. In a multi-component flow (connector → core → DB, or scheduler → task → connector call), add logging at each boundary to see *where* it actually breaks before diving into any one component. This project's star topology (D6: connector ↔ core, never connector ↔ connector) makes it easy to mislocate a bug in the wrong module — verify which side of the boundary the bad data is on.
5. If the bad value's origin isn't obvious, trace backward through the call chain — see [root-cause-tracing](../root-cause-tracing/SKILL.md).

## Phase 2 — Pattern analysis

Find a working example of the same pattern elsewhere in the codebase (another connector, another test). List every difference between it and the broken case, however small — don't assume something "can't matter."

## Phase 3 — Hypothesis and testing

State one hypothesis ("I think X causes this because Y"), make the smallest possible change to test it, and verify before moving on. Don't stack multiple speculative fixes at once — you won't know which one worked, or whether a new bug came from the pile.

## Phase 4 — Implementation

1. Write a failing test that reproduces the bug first (see [test-driven-development](../test-driven-development/SKILL.md)) — never fix a bug without one.
2. Make the single fix addressing the root cause. No bundled refactoring.
3. Verify: does the new test pass, do the others still pass, is the original symptom actually gone?
4. **If it doesn't work, don't just try fix #4.** After 3 failed fix attempts in the same area, stop — that pattern (each fix revealing a new problem elsewhere, or needing "just a bit more refactoring") usually means the architecture itself is wrong, not that you haven't found the right patch yet. Raise it with the user instead of continuing to poke at it.

## Red flags — stop and return to Phase 1

"Quick fix for now, investigate later"; "let me just try changing X"; proposing a fix before tracing where bad data originates; "I don't fully understand this but it might work."

See also [verification-before-completion](../verification-before-completion/SKILL.md) — a fix isn't done until you've run the verification, not until it "should" work.
