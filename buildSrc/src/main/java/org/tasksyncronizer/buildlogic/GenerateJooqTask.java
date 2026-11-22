package org.tasksyncronizer.buildlogic;

import org.flywaydb.core.Flyway;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;
import org.jooq.codegen.GenerationTool;
import org.jooq.meta.jaxb.Configuration;
import org.jooq.meta.jaxb.Database;
import org.jooq.meta.jaxb.Generate;
import org.jooq.meta.jaxb.Generator;
import org.jooq.meta.jaxb.Jdbc;
import org.jooq.meta.jaxb.Target;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Generates jOOQ sources from the Flyway-migrated schema. Spins up a
 * throwaway Testcontainers PostgreSQL instance, applies every migration
 * under {@link #getMigrationsDir()}, runs jOOQ codegen against it, and
 * tears the container down — reproducible on any machine (including CI)
 * without a persistent dev database (see design.md).
 */
public abstract class GenerateJooqTask extends DefaultTask {

    private static final String POSTGRES_IMAGE = "postgres:16-alpine";
    private static final String TARGET_PACKAGE = "org.tasksyncronizer.core.jooq";

    @InputDirectory
    public abstract DirectoryProperty getMigrationsDir();

    @OutputDirectory
    public abstract DirectoryProperty getOutputDir();

    @TaskAction
    public void generate() throws Exception {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(POSTGRES_IMAGE)) {
            postgres.start();

            Flyway.configure()
                    .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .locations("filesystem:" + getMigrationsDir().get().getAsFile().getAbsolutePath())
                    .load()
                    .migrate();

            Configuration configuration = new Configuration()
                    .withJdbc(new Jdbc()
                            .withDriver("org.postgresql.Driver")
                            .withUrl(postgres.getJdbcUrl())
                            .withUser(postgres.getUsername())
                            .withPassword(postgres.getPassword()))
                    .withGenerator(new Generator()
                            .withDatabase(new Database()
                                    .withInputSchema("public")
                                    .withExcludes("flyway_schema_history"))
                            // The baseline schema has no domain tables yet (this change's
                            // scope stops at the migration/codegen pipeline itself), so
                            // without this flag jOOQ would skip codegen output entirely.
                            // Keeping it on makes the pipeline visibly produce a source
                            // file today, and is harmless once real tables exist.
                            .withGenerate(new Generate().withEmptySchemas(true))
                            .withTarget(new Target()
                                    .withPackageName(TARGET_PACKAGE)
                                    .withDirectory(getOutputDir().get().getAsFile().getAbsolutePath())));

            GenerationTool.generate(configuration);
        }
    }
}
