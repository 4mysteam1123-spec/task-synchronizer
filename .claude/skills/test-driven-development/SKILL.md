---
name: test-driven-development
description: Write the failing test first, watch it fail, then write the minimal code to pass. Use before writing any production code — new features, bug fixes, refactors, connector logic.
---

# Test-Driven Development (TDD)

## The Iron Law

```
NO PRODUCTION CODE WITHOUT A FAILING TEST FIRST
```

Wrote code before the test? Delete it. Start over from a failing test — don't keep it "as reference" and adapt tests around it.

**Exceptions (ask the user first):** throwaway prototypes, generated code, config files.

## Red-Green-Refactor

1. **RED** — write one minimal JUnit 5 test for one behavior. Real objects/Testcontainers over mocks unless isolation genuinely requires a mock.
2. **Verify RED** — run it (`./gradlew test --tests "..."`). Confirm it fails, and fails for the *expected* reason (missing feature, not a typo). A test that passes immediately is testing existing behavior — fix the test.
3. **GREEN** — write the simplest code that passes. No extra options/config/abstraction beyond what the test demands.
4. **Verify GREEN** — run it again. Confirm it passes, other tests still pass, output is clean.
5. **REFACTOR** — clean up only while green; don't add behavior.
6. Repeat for the next behavior.

## Why order matters

Tests written after the code pass immediately, which proves nothing — you can't tell if they test the right thing, test the implementation instead of the behavior, or missed edge cases you forgot while implementing. Watching a test fail first is what proves it actually exercises the code.

## Common rationalizations — all mean "stop, start over with TDD"

| Excuse | Reality |
|---|---|
| "Too simple to test" | Simple code breaks too; the test costs 30 seconds |
| "I'll test after" | A test that never failed proves nothing |
| "Already manually tested it" | Ad-hoc, not repeatable, no record |
| "Deleting this working code is wasteful" | Sunk cost — untested code is the actual debt |
| "Bug fix is obvious, skip the repro test" | Never fix a bug without a test that reproduces it first |

## In this project

- Connector work (D8 contract: `checkAccess`, `listChanged`, `get`, `create`, `update`, `delete`, `listIds`) needs field-mapping unit tests plus WireMock-stubbed contract tests — see [add-tracker-adapter](../add-tracker-adapter/SKILL.md).
- Prefer Testcontainers over mocking PostgreSQL/MinIO where the behavior under test is the persistence/storage layer itself.
- See [testing-anti-patterns](../testing-anti-patterns/SKILL.md) for what *not* to do with mocks, and [verification-before-completion](../verification-before-completion/SKILL.md) before claiming a task done.
