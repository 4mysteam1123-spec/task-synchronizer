package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The vocabulary's half of OPS-25 and OPS-26: a refused creation is a cause of
 * its own, and exactly one cause is one a retry cannot fix.
 */
class RetryableCausesTest {

    @Test
    @DisplayName("OPS-25: a refused creation is its own cause and carries the refusal's type")
    void aRefusedCreationIsACauseOfItsOwn() {
        assertThat(IncidentClassifier.of("CREATE_REFUSED")).isPresent();
        assertThat(IncidentClassifier.CREATE_REFUSED.admitsField("errorType")).isTrue();
        assertThat(IncidentClassifier.CREATE_REFUSED.admitsField("side")).isTrue();
    }

    @Test
    @DisplayName("OPS-26: CREATE_UNCONFIRMED is the one cause a retry cannot fix")
    void onlyAnUnconfirmedCreationIsNotRetryable() {
        assertThat(Arrays.stream(IncidentClassifier.values()).filter(c -> !c.retryable()))
                .as("a second create after an unknown outcome may be a duplicate (IL-8.2)")
                .containsExactly(IncidentClassifier.CREATE_UNCONFIRMED);
    }
}
