package org.tasksyncronizer.connectors.sferatasks;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 2.1: where this connector's credentials come from, and where they may
 * never appear (N10, D90, D91).
 *
 * <p>The core has nowhere to put a credential — a side declaration in a flow's
 * configuration carries a connector <em>name</em> and nothing else — so the
 * only supported answer is the deployment's own environment, read here.
 */
class SferaTasksSettingsTest {

    /** Unmistakably fake, so a secret scanner has nothing to think about. */
    private static final String TOKEN = "not-a-real-token-for-tests";

    @Test
    void readsTheBaseUrlAndTokenFromTheEnvironment() {
        SferaTasksSettings settings = SferaTasksSettings.from(Map.of(
                "SFERA_TASKS_BASE_URL", "https://sfera.example.org",
                "SFERA_TASKS_TOKEN", TOKEN)::get);

        assertThat(settings.baseUrl()).isEqualTo("https://sfera.example.org");
        assertThat(settings.token()).isEqualTo(TOKEN);
    }

    @Test
    void aMissingBaseUrlFailsAtConstructionNamingTheVariable() {
        assertThatThrownBy(() -> SferaTasksSettings.from(Map.of("SFERA_TASKS_TOKEN", TOKEN)::get))
                .as("a connector that starts without its base URL fails on every batch instead, "
                        + "in a log nobody reads as a deployment mistake")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SFERA_TASKS_BASE_URL");
    }

    @Test
    void aMissingTokenFailsAtConstructionNamingTheVariable() {
        assertThatThrownBy(() -> SferaTasksSettings.from(
                Map.of("SFERA_TASKS_BASE_URL", "https://sfera.example.org")::get))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SFERA_TASKS_TOKEN");
    }

    @Test
    void aTrailingSlashOnTheBaseUrlDoesNotBecomeADoubleSlashOnEveryPath() {
        SferaTasksSettings settings = SferaTasksSettings.from(Map.of(
                "SFERA_TASKS_BASE_URL", "https://sfera.example.org/",
                "SFERA_TASKS_TOKEN", TOKEN)::get);

        assertThat(settings.baseUrl()).isEqualTo("https://sfera.example.org");
    }

    @Test
    void theTokenIsNotInTheSettingsOwnRendering() {
        SferaTasksSettings settings = SferaTasksSettings.from(Map.of(
                "SFERA_TASKS_BASE_URL", "https://sfera.example.org",
                "SFERA_TASKS_TOKEN", TOKEN)::get);

        assertThat(settings.toString())
                .as("a settings object logged at startup would put the bearer token in the log (D91)")
                .doesNotContain(TOKEN);
    }
}
