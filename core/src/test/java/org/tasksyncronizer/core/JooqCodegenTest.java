package org.tasksyncronizer.core;

import org.junit.jupiter.api.Test;

import java.io.File;

import static org.assertj.core.api.Assertions.assertThat;

class JooqCodegenTest {

    @Test
    void jooqCodegenProducesGeneratedSources() {
        File generatedDir = new File("build/generated-sources/jooq/org/tasksyncronizer/core/jooq");

        assertThat(generatedDir).as("jOOQ codegen output directory").isDirectory();
        File[] generatedFiles = generatedDir.listFiles((dir, name) -> name.endsWith(".java"));
        assertThat(generatedFiles).as("generated jOOQ sources").isNotEmpty();
    }
}
