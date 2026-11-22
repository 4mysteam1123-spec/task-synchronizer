package org.tasksyncronizer.connectors.mstfs;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 4.1/4.3: the two settings this connector needs, where they come from,
 * and what a message about them may say (N10, D90, D91).
 */
class MsTfsSettingsTest {

    private static final String PAT = "test-only-personal-access-token";

    private static Map<String, String> environment() {
        Map<String, String> environment = new HashMap<>();
        environment.put(MsTfsSettings.COLLECTION_URL_VARIABLE, "https://tfs.example.org/DefaultCollection");
        environment.put(MsTfsSettings.PAT_VARIABLE, PAT);
        return environment;
    }

    @Test
    @DisplayName("both settings are read from the deployment's environment")
    void readsBothFromTheEnvironment() {
        MsTfsSettings settings = MsTfsSettings.from(environment()::get);

        assertThat(settings.collectionUrl()).isEqualTo("https://tfs.example.org/DefaultCollection");
        assertThat(settings.personalAccessToken()).isEqualTo(PAT);
    }

    @Test
    @DisplayName("a trailing slash on the collection URL is dropped, since paths are appended verbatim")
    void dropsATrailingSlash() {
        Map<String, String> environment = environment();
        environment.put(MsTfsSettings.COLLECTION_URL_VARIABLE, "https://tfs.example.org/DefaultCollection/");

        assertThat(MsTfsSettings.from(environment::get).collectionUrl())
                .isEqualTo("https://tfs.example.org/DefaultCollection");
    }

    @Test
    @DisplayName("a missing setting fails at construction, naming the variable")
    void aMissingSettingFailsAtConstruction() {
        Map<String, String> withoutUrl = environment();
        withoutUrl.remove(MsTfsSettings.COLLECTION_URL_VARIABLE);

        assertThatThrownBy(() -> MsTfsSettings.from(withoutUrl::get))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(MsTfsSettings.COLLECTION_URL_VARIABLE);
    }

    @Test
    @DisplayName("a missing token names the variable and never its value")
    void aMissingTokenNamesTheVariableNotItsValue() {
        Map<String, String> blankToken = environment();
        blankToken.put(MsTfsSettings.PAT_VARIABLE, "   ");

        assertThatThrownBy(() -> MsTfsSettings.from(blankToken::get))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(MsTfsSettings.PAT_VARIABLE)
                .hasMessageNotContaining("   ");
    }

    @Test
    @DisplayName("D90: the settings object renders without its token, because it is what gets logged at startup")
    void doesNotRenderItsToken() {
        assertThat(MsTfsSettings.from(environment()::get).toString())
                .doesNotContain(PAT)
                .contains("redacted");
    }
}
