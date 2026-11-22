package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionLevel;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 2.1 and 2.1a: the two settings this capability declares in a flow's
 * document, and the one it deliberately does not (CD-3, CD-13, CD-17).
 *
 * <p><b>Two sections rather than one</b>, because they sit at two levels and a
 * section attaches to exactly one. Δ is a property of one external system's
 * visibility lag, measured per selection (D38, CD-3), so it is selection level;
 * the propagation target is one flow's business requirement (N7, CD-17), so it
 * is flow level. Merging them would put one of the two where its own
 * requirement says it does not belong.
 */
class ChangeDetectionSectionsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final FlowConfigValidator validator = new FlowConfigValidator(
            SectionSchemaRegistry.of(
                    ChangeDetectionSections.CHANGE_DETECTION, ChangeDetectionSections.PROPAGATION_LAG),
            DeployedConnectors.unknown());

    @Test
    void theOverlapWindowIsRegisteredPerSelectionUnderItsOwnReservedKey() {
        assertThat(ChangeDetectionSections.CHANGE_DETECTION.key())
                .isEqualTo(ChangeDetectionSections.CHANGE_DETECTION_KEY);
        assertThat(ChangeDetectionSections.CHANGE_DETECTION.level())
                .as("Δ is the visibility lag of one external system read under one selection (D38)")
                .isEqualTo(SectionLevel.SELECTION);
    }

    @Test
    void thePropagationTargetIsRegisteredPerFlowUnderItsOwnReservedKey() {
        assertThat(ChangeDetectionSections.PROPAGATION_LAG.key())
                .isEqualTo(ChangeDetectionSections.PROPAGATION_LAG_KEY);
        assertThat(ChangeDetectionSections.PROPAGATION_LAG.level())
                .as("N7's target is a business requirement of the whole flow (CD-17)")
                .isEqualTo(SectionLevel.FLOW);
    }

    @Test
    void aDeclaredOverlapWindowIsAcceptedAndRead() {
        JsonNode document = document("""
                {"sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                 "selections": {"task": {"changeDetection": {"overlapWindow": "PT12M"}}}}""");

        assertThat(validator.validate(document)).isEmpty();
        assertThat(settings(document).overlapWindow()).isEqualTo(Duration.ofMinutes(12));
    }

    /**
     * A selection that declares nothing still polls, under a window wide enough
     * for a system queried straight against its primary store (D38's 1–2
     * minutes) with margin over it. A connector behind a search index owes a
     * wider one — which the documentation says and nothing here can derive,
     * since the lag belongs to that system and not to this platform.
     */
    @Test
    void anUndeclaredOverlapWindowFallsBackToTheDocumentedDefault() {
        assertThat(settings(bareFlow()).overlapWindow()).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void aDeclaredPropagationTargetIsAcceptedAndRead() {
        JsonNode document = document("""
                {"sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                 "selections": {"task": {}},
                 "propagationLag": {"target": "PT5M"}}""");

        assertThat(validator.validate(document)).isEmpty();
        assertThat(settings(document).propagationTarget()).isEqualTo(Duration.ofMinutes(5));
    }

    /** N7's own number, stated by the requirement rather than chosen here. */
    @Test
    void anUndeclaredPropagationTargetIsFifteenMinutes() {
        assertThat(settings(bareFlow()).propagationTarget()).isEqualTo(Duration.ofMinutes(15));
    }

    /**
     * CD-13.2. How often a job takes the flow's advisory lock is the serving
     * nodes' throughput question, not an analyst's, so the poll interval is a
     * deployment property and this section refuses the key <em>by name</em>.
     * Accepted and ignored, it would be a setting whose author believes it is
     * in force.
     */
    @Test
    void aPollIntervalDeclaredInTheSectionIsRefusedByName() {
        JsonNode document = document("""
                {"sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                 "selections": {"task": {"changeDetection":
                     {"overlapWindow": "PT5M", "pollInterval": "PT1M"}}}}""");

        assertThat(validator.validate(document))
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains("pollInterval"));
    }

    @Test
    void anOverlapWindowThatIsNotADurationIsRefusedAtSaveTime() {
        JsonNode document = document("""
                {"sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                 "selections": {"task": {"changeDetection": {"overlapWindow": "5 minutes"}}}}""");

        assertThat(validator.validate(document))
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains("PT5M"));
    }

    /**
     * A Δ of zero absorbs no visibility lag at all: every record committed after
     * the last cycle's newest observation and visible only afterwards is lost,
     * silently. An analyst writes it only by mistake.
     */
    @Test
    void aZeroOverlapWindowIsRefusedAtSaveTime() {
        JsonNode document = document("""
                {"sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                 "selections": {"task": {"changeDetection": {"overlapWindow": "PT0S"}}}}""");

        assertThat(validator.validate(document))
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains("positive"));
    }

    @Test
    void aPropagationTargetThatIsNotPositiveIsRefusedAtSaveTime() {
        JsonNode document = document("""
                {"sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                 "selections": {"task": {}},
                 "propagationLag": {"target": "-PT5M"}}""");

        assertThat(validator.validate(document))
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains("positive"));
    }

    /**
     * The reader and the save-time check apply one rule, not two copies of it.
     * Two independently written copies of "is this a positive ISO-8601
     * duration" eventually disagree, and the analyst meets the disagreement as a
     * job failing on a document the save path accepted.
     */
    @Test
    void theReaderRefusesWhatTheCheckReports() {
        JsonNode document = document("""
                {"sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                 "selections": {"task": {"changeDetection": {"overlapWindow": "PT0S"}}}}""");

        assertThatThrownBy(() -> settings(document)).isInstanceOf(IllegalArgumentException.class);
    }

    private static ChangeDetectionSettings settings(JsonNode document) {
        return ChangeDetectionSettings.of(FlowConfigEnvelope.of(document), "task");
    }

    private static JsonNode bareFlow() {
        return document("""
                {"sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                 "selections": {"task": {}}}""");
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
