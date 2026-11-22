## Context

See proposal.md - Why. AGENTS.md already names the target module layout (`core/`, `connectors/<system-name>/`, `app/`) and the full stack (§8.1 of the requirements doc); this design fixes the concrete Gradle mechanics — module wiring, version catalog, migration/codegen pipeline, CI — that make that layout real and buildable.

## Goals / Non-Goals

**Goals:**
- A module boundary that makes the star topology (D6) a build-time fact, not a convention someone can quietly violate.
- One place to bump a dependency version, ever — no version drift between modules.
- A working, if trivial, path from "SQL migration file" to "generated jOOQ code" to "compiled JAR," so the first real capability that adds a table doesn't also have to invent that pipeline.
- `./gradlew build`/`test`/`run` true on day one, matching what AGENTS.md and CONTRIBUTING.md already assert.

**Non-Goals:**
- Defining any real table (`entity_pair` and friends belong to `canon-model`/`entity-pair-lifecycle`).
- Implementing any connector or wiring one into `app` (belongs to `connector-contract` plus a future per-system change).
- Choosing a specific CI provider's advanced features (caching strategy, matrix builds, release automation) — this design only requires that build+test run on push/PR; provider-specific tuning is an implementation detail free to evolve later.
- Deciding the final root package name conclusively — a reasonable default is chosen below, but renaming it later is a mechanical, low-risk refactor, not a design-load-bearing decision.

## Decisions

**Three top-level module groups (`core`, `app`, `connectors/*`), not a flatter or deeper layout.** Alternative considered: a single module with packages instead of Gradle modules. Rejected because Gradle's module boundary is enforced at compile/dependency-graph level — a package-only boundary relies on code review catching a stray `import connectors.jira.*` inside `core`, which is exactly the kind of drift D6 exists to prevent. A `connectors` *group* (directory, not a module itself) rather than a flat list at the root keeps the root `settings.gradle` readable as connectors are added one at a time by future changes, without this change having to pre-declare connector names it doesn't yet know.

**Gradle version catalog (`gradle/libs.versions.toml`) as the single source of dependency versions.** Alternative considered: pin versions directly in each module's `build.gradle`. Rejected because the stack (§8.1) is shared across modules that will each need overlapping libraries (e.g. both `core` and a future connector need JUnit 5/AssertJ/WireMock for tests); a catalog is Gradle's built-in mechanism for exactly this, avoids version-skew bugs, and gives every future connector module a ready-made source of already-vetted (OSI-licensed, N4) dependency coordinates to reuse rather than re-research.

**jOOQ codegen against a Testcontainers-provisioned PostgreSQL, run as a Gradle task, not against a long-lived dev database.** Alternative considered: point codegen at a developer's locally running Postgres. Rejected because it makes codegen non-reproducible and CI-unfriendly (CI has no persistent dev DB to point at); a Testcontainers-backed codegen task spins up a throwaway instance, applies Flyway migrations, generates jOOQ sources, and tears down — reproducible on any machine including CI, and consistent with the project's chosen test stack (Testcontainers is already in §8.1 for this exact reason).

**A trivial Spring Boot entry point that boots and shuts down, rather than deferring `app` until a real capability needs it.** Alternative considered: skip creating `app` in this change and let `connector-contract` or the first connector change introduce it. Rejected because N6 ("single deployable artifact") is a structural property of how `core` and connectors get packaged, not an incidental detail — proving the packaging story works (one JAR, `java -jar` runs it) before any domain code exists means a future capability's implementation never has to debug packaging and business logic at the same time.

**Package root: `org.tasksyncronizer` with `core`, `app`, `connectors.<system>` sub-packages mirroring the module layout.** Alternative considered: no fixed convention, let each module choose its own root package. Rejected because a predictable, module-mirroring package layout is what makes a build-time dependency-graph check (e.g. an ArchUnit-style rule, left as a follow-up) meaningful — "no `connectors.*` import in `core`" is only checkable if the packages actually align with the modules. The exact root package string is low-stakes and renamable later; consistency of the convention is what matters.

## Risks / Trade-offs

- **Version catalog centralization can become a bottleneck if two modules genuinely need conflicting versions of the same library** → accepted risk; §8.1's stack is a deliberately curated, non-overlapping set (each library owns a distinct concern), so a real conflict is unlikely. If one arises, a module-local override remains possible in Gradle without abandoning the catalog for everything else.
- **jOOQ codegen via Testcontainers adds a Docker dependency to the local build** → matches N1 (on-prem deployment) and the existing test stack choice (Testcontainers is already required for §8.1's test dependencies), so this doesn't introduce a new environmental requirement, only extends an existing one from test-time to build-time for the `core` module specifically.
- **An empty `app` entry point with nothing wired in could bit-rot or mislead a reader into thinking more exists than does** → mitigated by keeping it deliberately minimal (boot + shutdown, no fake endpoints) and by AGENTS.md's "Status" section already flagging the repository as early-bootstrap; this change doesn't change that framing, it makes the described scaffolding real.

## Migration Plan

This is a greenfield addition to an empty repository — there is no prior build to migrate from and no rollback concern beyond reverting the commit(s) that introduce the module tree. Sequencing for implementation (also reflected in tasks.md):
1. Root `settings.gradle` + version catalog.
2. `core` module (empty, plus Flyway/jOOQ wiring and baseline migration).
3. `app` module (Spring Boot entry point, depends on `core`, produces the JAR).
4. CI workflow running build + test.
5. Harness follow-up (tracked separately, not part of this change's tasks): update AGENTS.md's "Build & test commands" and "Planned architecture" sections to drop their conditional framing, and extend `.claude/settings.json` Gradle permissions to module-qualified variants (e.g. `./gradlew :core:test`) once module names are final.
