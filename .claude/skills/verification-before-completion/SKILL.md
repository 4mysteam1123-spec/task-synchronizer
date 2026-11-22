---
name: verification-before-completion
description: Run the actual verification command and read its output before claiming tests pass, a build succeeds, or a task is done. Use before any completion claim, commit, or PR.
---

# Verification Before Completion

**Core principle:** evidence before claims. Claiming work is done without having just verified it is not efficiency, it's a false report.

## The gate

```
BEFORE claiming any status:
1. Identify what command actually proves the claim
2. Run it, fresh and complete — not a partial or previous run
3. Read the full output and exit code
4. Only then state the result, with the evidence
```

## What each claim actually requires

| Claim | Requires | Not sufficient |
|---|---|---|
| Tests pass | `./gradlew test` output, 0 failures | "should pass now" |
| Build succeeds | `./gradlew build`, exit 0 | Editor/IDE not showing errors |
| Bug fixed | The original failing test now passes | Code changed, assumed fixed |
| Connector meets D8 | Contract test suite run against it | Code looks complete |
| Delegated agent finished | Diff/output actually checked | Agent's own "done" report |

## Red flags — stop and go run the command

Reaching for "should work now", "looks correct", satisfaction language ("done!", "that fixes it") before having run anything this turn, or about to commit/open a PR on the strength of a build that ran several edits ago.

This directly backs CONTRIBUTING.md's requirement that `./gradlew build` and `./gradlew test` pass before opening a PR — that's a gate to actually run, not a formality to assume.
