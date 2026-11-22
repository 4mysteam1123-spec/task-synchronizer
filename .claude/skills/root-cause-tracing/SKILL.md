---
name: root-cause-tracing
description: Trace a bug backward through the call chain to its original trigger instead of patching where it surfaces. Use when an error appears deep in the stack or far from where the bad state originated.
---

# Root Cause Tracing

**Core principle:** trace backward through the call chain until you find the original trigger, then fix at the source — not where the error happened to surface.

## Process

1. **Observe the symptom** — the error/wrong value as it appears.
2. **Find the immediate cause** — what code directly produced it?
3. **Ask what called that**, and with what arguments — keep walking up one frame at a time.
4. **Keep tracing** until you reach the actual origin (a bad default, an uninitialized field read too early, a mis-mapped field crossing the connector/core boundary).
5. **Fix at the source.** Then consider adding validation at each layer the bad value passed through (defense in depth) so the same class of bug fails loudly next time instead of propagating silently.

## Relevant to this project's shape

The star topology (D6) and canonical-model boundary (D6/D7) mean a bad value often crosses from connector-native shape into canonical fields (or back) before it surfaces as an error several layers later — in the three-way merge, the entity-pair state machine, or a downstream connector's `update`. When tracing, explicitly check which side of the connector/core boundary introduced the bad value rather than assuming it originated where the exception was thrown.

## Instrumentation when manual tracing stalls

Log at each boundary before the operation that eventually fails — not after catching the failure — including the actual values, not just "something is wrong":

```java
log.debug("entityPair sync: canonicalId={}, sourceUpdatedAt={}, targetUpdatedAt={}, cursor={}",
    canonicalId, sourceUpdatedAt, targetUpdatedAt, cursor);
```

Run once, grep the output, and read the values at each layer to see exactly where the trail goes wrong — then trace from there instead of guessing.

**Never fix just where the error appears** — that's a symptom patch, and the same root cause will resurface elsewhere.
