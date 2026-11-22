---
name: testing-anti-patterns
description: Never assert on mock behavior, add test-only methods to production classes, or mock without understanding side effects. Use when writing or reviewing tests, or tempted to add a mock.
---

# Testing Anti-Patterns

**Core principle:** test what the code does, not what the mock does. Mocks isolate — they are never the thing under test.

## 1. Testing mock behavior

```java
// ❌ Verifies the stub returns what you told it to
when(jiraClient.getIssue(id)).thenReturn(fakeIssue);
assertThat(connector.get(id)).isEqualTo(mapFromFake(fakeIssue));
```
This only proves the mapping code echoes the mock, not that it's correct against real API shapes. Prefer WireMock stubbing a real HTTP response body over mocking the client interface — it exercises actual deserialization.

## 2. Test-only methods on production classes

If a method only exists for `@AfterEach` cleanup or test setup, it doesn't belong on the production class (e.g. a connector or the canonical-model repository). Put it in a test-utilities class instead — a stray reset/destroy method is a foot-gun if ever called from production code.

## 3. Mocking without understanding dependencies

Before mocking any collaborator, ask what side effects the real call has and whether the test depends on them. Mocking `entityPairRepo.save(...)` away can silently break a test asserting on state that save was supposed to produce. When unsure, run the test against the real implementation first, observe what it actually needs, then mock at the narrowest point (e.g. the outbound HTTP call, not the whole connector).

## 4. Incomplete mocks / stub payloads

A hand-built WireMock JSON fixture that only includes the fields the current test reads will silently diverge from what the real tracker API returns (extra fields, nested objects) and pass tests while breaking in production. Mirror the real response shape completely, not just the fields today's assertion touches.

## 5. Tests as an afterthought

"Implementation done, tests to follow" is not done — see [test-driven-development](../test-driven-development/SKILL.md). Tests written after the fact tend to assert what the code does rather than what it should do.

## Warning signs

Mock setup longer than the test body itself; a test that breaks when the mock's internals change but the real behavior didn't; can't explain in one sentence why this particular mock is needed. When mocking gets this complicated, a Testcontainers/WireMock integration test is usually simpler and more trustworthy.
