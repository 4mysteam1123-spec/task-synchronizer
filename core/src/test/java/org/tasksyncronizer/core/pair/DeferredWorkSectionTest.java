package org.tasksyncronizer.core.pair;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionLevel;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 3.5: the deferred-work TTL is one per-flow parameter, declared in this
 * capability's own section of the configuration document (D30, D11) — never by
 * extending the envelope schema, and never read from anywhere else.
 */
class DeferredWorkSectionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final FlowConfigValidator validator = new FlowConfigValidator(
            SectionSchemaRegistry.of(PairLifecycleSections.DEFERRED_WORK),
            DeployedConnectors.unknown());

    @Test
    void theSectionIsRegisteredAtTheFlowLevelUnderItsOwnReservedKey() {
        assertThat(PairLifecycleSections.DEFERRED_WORK.key())
                .isEqualTo(PairLifecycleSections.DEFERRED_WORK_KEY);
        assertThat(PairLifecycleSections.DEFERRED_WORK.level())
                .as("one wait per flow, not per selection — D30 collapses it to a single value")
                .isEqualTo(SectionLevel.FLOW);
    }

    @Test
    void aDeclaredTtlAndSweepIntervalAreAccepted() {
        JsonNode document = flowWith("""
                {"ttl": "PT36H", "sweepInterval": "PT5M"}
                """);

        assertThat(validator.validate(document)).isEmpty();
        assertThat(DeferredWorkSettings.from(document))
                .isEqualTo(new DeferredWorkSettings(Duration.ofHours(36), Duration.ofMinutes(5)));
    }

    @Test
    void aFlowThatDeclaresNoSectionFallsBackToTheDefaults() {
        JsonNode document = json("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {}}
                }
                """);

        assertThat(validator.validate(document)).isEmpty();
        assertThat(DeferredWorkSettings.from(document)).isEqualTo(DeferredWorkSettings.DEFAULTS);
    }

    @Test
    void aTtlThatIsNotADurationIsRefusedWithItsPlaceInTheDocument() {
        List<ConfigViolation> violations = validator.validate(flowWith("""
                {"ttl": "one day"}
                """));

        assertThat(violations).isNotEmpty();
        assertThat(violations).allSatisfy(violation ->
                assertThat(violation.path()).contains(PairLifecycleSections.DEFERRED_WORK_KEY));
    }

    @Test
    void aNonPositiveTtlIsRefused() {
        // A TTL of zero would abandon every wait on the first sweep — the
        // schema cannot say that, so the section's own check does.
        assertThat(validator.validate(flowWith("""
                {"ttl": "PT0S"}
                """))).isNotEmpty();
    }

    @Test
    void aNonPositiveSweepIntervalIsRefused() {
        assertThat(validator.validate(flowWith("""
                {"ttl": "PT24H", "sweepInterval": "PT0S"}
                """))).isNotEmpty();
    }

    @Test
    void anUnknownSettingInsideTheSectionIsRefusedByName() {
        assertThat(validator.validate(flowWith("""
                {"ttl": "PT24H", "operationTtl": "PT1H"}
                """)))
                .as("a second TTL for the same wait is exactly what D30 forbids")
                .isNotEmpty();
    }

    private static JsonNode flowWith(String section) {
        return json("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {}},
                  "%s": %s
                }
                """.formatted(PairLifecycleSections.DEFERRED_WORK_KEY, section));
    }

    private static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
