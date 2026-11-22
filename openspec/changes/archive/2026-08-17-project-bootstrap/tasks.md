## 1. Root project and version catalog

- [x] 1.1 Create root `settings.gradle` declaring the root project name and `include 'core', 'app'`; leave `connectors/` as an empty directory group with no modules included yet
- [x] 1.2 Create `gradle/libs.versions.toml` pinning every dependency named in requirements §8.1: Spring Boot 3, db-scheduler, jOOQ, Flyway, MinIO client, `com.dashjoin:jsonata`, `java-json-canonicalization` (RFC 8785 JCS), zjsonpatch, networknt/json-schema-validator, Resilience4j, Micrometer, OpenTelemetry Java Agent, JUnit 5, Testcontainers, WireMock, AssertJ, jqwik
- [x] 1.3 Add root `build.gradle` with shared conventions: Java 21 toolchain (`JavaLanguageVersion.of(21)`), common `tasks.test` configuration (JUnit 5 platform), applied consistently to subprojects
- [x] 1.4 Verify every dependency version in the catalog resolves against an OSI-approved license (N4), matching the license column already recorded in requirements §8.1

## 2. `core` module skeleton

- [x] 2.1 Create `core/build.gradle` depending only on catalog entries `core` needs (db-scheduler, jOOQ, Flyway, MinIO client, JSONata, JCS canonicalization, zjsonpatch, json-schema-validator, Resilience4j, Micrometer/OpenTelemetry, plus test-scope JUnit 5/Testcontainers/AssertJ/jqwik) — no Spring Boot starter, no `connectors:*` project dependency
- [x] 2.2 Establish `core`'s root package (e.g. `org.tasksyncronizer.core`) with an empty placeholder class or package-info, no domain logic
- [x] 2.3 Add Flyway wiring in `core` pointed at `core/src/main/resources/db/migration`, with a baseline migration `V1__init.sql` (schema-creation only, no domain tables — those belong to future capabilities)
- [x] 2.4 Add jOOQ codegen Gradle task wired to a Testcontainers-provisioned PostgreSQL: spin up Postgres, apply Flyway migrations, generate jOOQ sources into `core`'s generated-sources directory, tear down
- [x] 2.5 Unit/integration test: baseline Flyway migration applies cleanly against a fresh Testcontainers Postgres instance and records itself in Flyway's schema-history table
- [x] 2.6 Integration test: jOOQ codegen task runs end-to-end and produces generated sources without manual steps

## 3. `app` module and packaging

- [x] 3.1 Create `app/build.gradle` with the Spring Boot Gradle plugin, `spring-boot-starter`, and a project dependency on `core`
- [x] 3.2 Add a minimal Spring Boot `@SpringBootApplication` entry point in `app` (e.g. `org.tasksyncronizer.app.Application`) that boots and shuts down cleanly, with no domain wiring
- [x] 3.3 Configure the Spring Boot Gradle plugin's `bootJar` task so `./gradlew build` produces exactly one runnable JAR under `app/build/libs/`
- [x] 3.4 Integration test: `java -jar` against the built JAR starts and exits cleanly (smoke test, no assertions beyond successful boot/shutdown)

## 4. Structural enforcement of star topology

- [x] 4.1 Confirm (and add a build-time check, e.g. `./gradlew :core:dependencies` assertion in CI, or an ArchUnit-style test if introduced later) that `core` has zero `connectors:*` project dependencies
- [x] 4.2 Document in a short module-level README or `core/build.gradle` comment why `core` must never depend on a `connectors:*` module (D6), so the constraint survives even if the automated check is removed later

## 5. Continuous integration

- [x] 5.1 Add a CI workflow that runs `./gradlew build` and `./gradlew test` on every push and pull request
- [x] 5.2 Verify the workflow reports pass/fail status visibly on a pull request

## 6. Verification

- [x] 6.1 Run `./gradlew build` and `./gradlew test` on a clean checkout and confirm both succeed with zero test failures
- [x] 6.2 Add a new connector module stub under `connectors/` (temporary, for verification only — revert before merge) and confirm it builds without any modification to `core`, then revert
