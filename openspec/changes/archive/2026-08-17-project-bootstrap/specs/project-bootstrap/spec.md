## Purpose

Provides the buildable Gradle multi-module project skeleton — module layout, pinned dependency versions, and empty migration/CI scaffolding — that every domain capability (canon-model, connector-contract, and beyond) is implemented into, per the target architecture named in AGENTS.md and the stack fixed in `docs/sync-platform-requirements-v2.0.md` §8.1.

## ADDED Requirements

### Requirement: Multi-module project structure enforces star topology
The build SHALL define at least a `core` module and an `app` module, plus a `connectors` module group, declared in a single root `settings.gradle`. The `core` module SHALL NOT declare a build dependency on any `connectors:*` module, structurally enforcing the star topology (D6) at build time rather than by convention alone.

#### Scenario: Core module has no connector dependency
- **WHEN** the dependency graph of the `core` module is inspected (e.g. `./gradlew :core:dependencies`)
- **THEN** no `connectors:*` project dependency appears anywhere in the graph

#### Scenario: New connector module can be added without touching core
- **WHEN** a new module is added under `connectors/` and included in `settings.gradle`
- **THEN** `core`'s `build.gradle` and source require no modification for the new module to build (F2)

### Requirement: Single deployable artifact
The `app` module SHALL assemble a single runnable JAR containing `core`, all included `connectors` modules, and the Spring Boot runtime, with no separate orchestrator or scheduler process required to run the platform (N6).

#### Scenario: Build produces one runnable artifact
- **WHEN** `./gradlew build` completes successfully
- **THEN** exactly one runnable JAR exists under `app/build/libs/` that can be started with `java -jar`

### Requirement: Dependency versions are centrally pinned
All dependency versions for the stack fixed in requirements §8.1 (Spring Boot, db-scheduler, jOOQ, Flyway, MinIO client, JSONata, RFC 8785 JCS canonicalization library, zjsonpatch, networknt/json-schema-validator, Resilience4j, Micrometer, OpenTelemetry Java Agent, JUnit 5, Testcontainers, WireMock, AssertJ, jqwik) SHALL be declared in exactly one place (a Gradle version catalog), not duplicated or hardcoded per-module.

#### Scenario: Module build files reference the catalog, not literal versions
- **WHEN** any module's `build.gradle` declares a dependency from the pinned stack
- **THEN** it references the dependency via the version catalog (`libs.*`) rather than a literal version string

### Requirement: Build succeeds with no domain code
The project SHALL build and pass its test suite before any domain capability (canon-model, connector-contract, etc.) is implemented, so `./gradlew build` and `./gradlew test` — referenced in AGENTS.md and CONTRIBUTING.md's PR checklist — are true from the first commit of this capability onward.

#### Scenario: Clean checkout builds and tests green
- **WHEN** `./gradlew build` and `./gradlew test` are run on a fresh checkout of this capability's changes with no further code added
- **THEN** both commands complete successfully with zero test failures

### Requirement: Migration path from SQL schema to generated data-access code exists
The `core` module SHALL include a Flyway migration baseline and jOOQ code-generation wiring such that a future SQL migration (e.g. one introducing `entity_pair`, per D12) automatically produces corresponding generated jOOQ classes as part of the build, without hand-written data-access boilerplate.

#### Scenario: Baseline migration applies cleanly
- **WHEN** the Flyway baseline migration is run against an empty PostgreSQL instance
- **THEN** it applies without error and leaves Flyway's own schema-history table recording the baseline as applied

#### Scenario: jOOQ codegen runs against the migrated schema
- **WHEN** `./gradlew generateJooq` (or the project's equivalent codegen task) is run after the baseline migration
- **THEN** generated jOOQ sources are produced under `core`'s generated-sources directory without manual intervention

### Requirement: Continuous integration verifies the build on every change
A CI workflow SHALL run `./gradlew build` and `./gradlew test` on every push and pull request against the repository, so build/test health is verified continuously rather than only when a contributor remembers to run it locally.

#### Scenario: CI runs on a pull request
- **WHEN** a pull request is opened against the repository
- **THEN** the CI workflow executes `./gradlew build` and `./gradlew test` and reports pass/fail status on the pull request
