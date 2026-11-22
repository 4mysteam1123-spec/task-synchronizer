package org.tasksyncronizer.app;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * N6: one deployable artifact, scheduler embedded — no orchestrator process
 * alongside it, and no second jar for an operator to wonder about. Asserted on
 * the build output because that is what someone actually deploys.
 */
class SingleDeployableArtifactTest {

    @Test
    void theBuildProducesExactlyOneJar() {
        File libs = deployableJar().getParentFile();

        File[] jars = libs.listFiles((dir, name) -> name.endsWith(".jar"));

        assertThat(jars)
                .as("deployment is 'start this one artifact', so there must be nothing to choose between")
                .hasSize(1);
    }

    @Test
    void theSchedulerShipsInsideThatJar() throws Exception {
        try (JarFile jar = new JarFile(deployableJar())) {
            List<String> bundledLibraries = entriesOf(jar)
                    .filter(name -> name.startsWith("BOOT-INF/lib/"))
                    .collect(Collectors.toList());

            assertThat(bundledLibraries)
                    .as("the scheduler is embedded in the service, not deployed next to it (D33, N6)")
                    .anyMatch(name -> name.contains("db-scheduler"))
                    .anyMatch(name -> name.contains("postgresql"))
                    .anyMatch(name -> name.contains("flyway-core"))
                    .as("the sync engine itself ships in the same artifact")
                    .contains("BOOT-INF/lib/core.jar");
        }
    }

    @Test
    void theJarIsSelfExecutable() throws Exception {
        try (JarFile jar = new JarFile(deployableJar())) {
            assertThat(jar.getManifest().getMainAttributes().getValue("Main-Class"))
                    .as("`java -jar app.jar` must be the whole start procedure")
                    .isNotBlank();
        }
    }

    private static Stream<String> entriesOf(JarFile jar) {
        Enumeration<JarEntry> entries = jar.entries();
        Stream.Builder<String> names = Stream.builder();
        while (entries.hasMoreElements()) {
            names.add(entries.nextElement().getName());
        }
        return names.build();
    }

    private static File deployableJar() {
        File jar = new File(System.getProperty("app.jar.path"));
        assertThat(jar).exists();
        return jar;
    }
}
