package org.tasksyncronizer.app;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class JarSmokeTest {

    @Test
    void jarStartsAndExitsCleanly() throws Exception {
        String jarPath = System.getProperty("app.jar.path");
        assertThat(new File(jarPath)).exists();

        // redirectErrorStream + INHERIT avoids the child blocking on a full
        // stdout/stderr pipe (~64KB on Linux) if the process ever writes more
        // than that before exiting — e.g. a Spring context-startup failure
        // dumping a full condition-evaluation report and stack trace.
        Process process = new ProcessBuilder("java", "-jar", jarPath)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.INHERIT)
                .start();

        boolean finished = process.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
        }
        assertThat(finished).as("app should boot and exit within 60s").isTrue();
        assertThat(process.exitValue()).isZero();
    }
}
