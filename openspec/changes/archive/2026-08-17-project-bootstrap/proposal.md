## Why

Every existing capability (`connector-contract`, `canon-model`, `mapping-config`, …) is written against a Gradle multi-module Java layout that does not exist yet — the repository has no `settings.gradle`, no module directories, no dependency versions pinned, nothing `./gradlew build` can act on. AGENTS.md already names the target layout (`core/`, `connectors/<system-name>/`, `app/`) and the full stack (§8.1), but naming a layout is not creating it. Requirements doc §13 ("Первые шаги") starts at "fix the connector contract before writing code" and assumes a buildable project is already there to write that code into — it never says how the skeleton itself comes into being. Without this change, the first line of code for `connector-contract` or `canon-model` would also have to invent the module structure, the version catalog, and the Flyway/jOOQ wiring ad hoc, which is exactly the kind of undocumented, un-reviewed infrastructure decision this platform's proposal-first workflow exists to avoid.

## What Changes

- Create a Gradle (Groovy DSL) multi-module project: root `settings.gradle` including `core`, `app`, and a `connectors` module group with zero connector implementations yet (first connector module is added by a future connector-specific change, not this one).
- Add a root `build.gradle` with shared conventions (Java 21 toolchain, common test setup) and a Gradle version catalog (`gradle/libs.versions.toml`) pinning every dependency named in the stack (§8.1): Spring Boot 3, db-scheduler, jOOQ, Flyway, MinIO client, `com.dashjoin:jsonata`, `java-json-canonicalization` (RFC 8785 JCS), zjsonpatch, networknt/json-schema-validator, Resilience4j, Micrometer + OpenTelemetry Java Agent, and the test stack (JUnit 5, Testcontainers, WireMock, AssertJ, jqwik).
- Add per-module `build.gradle` for `core/` and `app/` wiring only the dependencies each module actually needs (`core/` gets the domain/runtime libraries; `app/` gets `spring-boot-starter` + a dependency on `core/` and produces the single deployable JAR — N6).
- Add an empty Flyway migration baseline (`core/src/main/resources/db/migration/V1__init.sql`, no-op or schema-creation only) and jOOQ codegen Gradle wiring pointed at a Testcontainers-provisioned PostgreSQL for code generation, so the `core` table schema future capabilities define (e.g. `entity_pair`) has a mechanical path from "SQL migration" to "generated jOOQ classes" from day one.
- Establish the Java package root (`org.tasksyncronizer` or equivalent, to be confirmed) and per-module package conventions matching the star topology (D6): `core` package tree has no dependency on any `connectors.*` package.
- Add a minimal Spring Boot application entry point in `app/` that boots and immediately shuts down (no wiring to real capabilities yet) so `./gradlew build`, `./gradlew test`, and `./gradlew run` — already referenced in AGENTS.md and CONTRIBUTING.md — become true today instead of aspirational.
- Add a CI workflow skeleton (build + test on push/PR) so the build/test commands are verified continuously rather than only locally.
- **Not in scope**: any connector module (first connector is `connector-contract`'s and a future per-system change's concern), any domain table beyond an empty baseline migration, any business logic in `core` or `app`.

No BREAKING changes — nothing depends on the current (nonexistent) build, so there is nothing to break.

## Capabilities

### New Capabilities
- `project-bootstrap`: the Gradle multi-module skeleton, dependency version catalog, and empty build/CI/migration scaffolding that every other capability's implementation builds on top of.

### Modified Capabilities
(none — this introduces infrastructure, not a change to any existing capability's domain requirements)

## Impact

- Depended on by every other capability change: `canon-model`, `connector-contract`, `mapping-config`, `change-detection`, `entity-pair-lifecycle`, `orchestration`, `conflict-resolution`, `deletions`, `initial-load`, `links-attachments`, `user-mapping`, `cross-flow-dependencies`, `revision-replay-steady-state`, `operator-console`, `multi-scope` — none of them can land code without a module to put it in. This is infrastructure ordering, not a domain dependency: it does not change what any of those capabilities require, only that their implementation tasks now have somewhere to run.
- Affects `AGENTS.md`'s "Planned architecture" and "Build & test commands" sections, which currently describe the target layout as aspirational ("Once the Gradle project is bootstrapped…") — this change is what makes that section literally true and it should be updated to drop the conditional framing once implemented.
- Affects `.claude/settings.json` permissions, currently scoped to `./gradlew build|test|run` at the root with no module-qualified variants (e.g. `./gradlew :core:test`) — should be extended once module names are final.
- Source: `docs/sync-platform-requirements-v2.0.md` §8.1 (stack table), §8.2 (rejected alternatives, license constraint N4), N2 (no direct DB access to external products — informs that `core`'s only DB dependency is its own PostgreSQL, not a connector's), N5 (JVM/Java), N6 (single deployable artifact, informs the `app` module producing one JAR), D6 (star topology, informs `core`/`connectors` package separation). §13 assumes this scaffolding exists but does not itself specify it — **this change introduces a new, undocumented-in-source infrastructure decision** (module layout, version catalog, CI skeleton) rather than citing an existing D-id; it should be added to the requirements doc as a new decision once accepted, since §13's "first steps" implicitly depend on it.
