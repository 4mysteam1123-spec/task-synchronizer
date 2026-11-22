---
name: condition-based-waiting
description: Replace arbitrary sleeps/timeouts in tests with polling for the actual condition. Use when a test has a race condition, timing-dependent behavior, or flakes under load/CI.
---

# Condition-Based Waiting

**Core principle:** wait for the actual condition you care about, not a guess about how long it takes.

## When this applies

Relevant anywhere async completion is being waited on: db-scheduler task execution, watermark/pagination progress, entity-pair state transitions, Testcontainers startup, WireMock stub delivery.

```java
// ❌ Guessing at timing
Thread.sleep(500);
assertThat(entityPairRepo.find(id)).isPresent();

// ✅ Waiting for the condition (Awaitility, already common with Testcontainers/Spring)
await().atMost(Duration.ofSeconds(5))
    .until(() -> entityPairRepo.find(id).isPresent());
```

Use `org.awaitility:awaitility` (or a small hand-rolled poll loop with a 10ms interval and an explicit timeout + descriptive failure message) instead of `Thread.sleep`.

## When an arbitrary wait is correct

Only when testing timing behavior itself (a debounce, a scheduled interval) — and only after first waiting for the triggering condition. Document *why* with a comment; don't let it stand unexplained.

## Common mistakes

- **No timeout** — a condition that's never met hangs the test suite forever. Always bound it.
- **Stale reads** — capture state once outside the loop instead of re-querying inside it.
- **Polling too tight** — hammering the DB/container every 1ms wastes CPU; 10-50ms is enough.

Flaky async tests are usually this pattern in disguise — before adding a retry or a longer sleep, check whether the test is racing a condition it could just wait for directly.
