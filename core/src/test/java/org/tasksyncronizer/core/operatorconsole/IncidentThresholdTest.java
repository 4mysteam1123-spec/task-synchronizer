package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 5 (OPS-11): a flow that keeps breaking on one cause is stopped rather
 * than left repeating a permanent refusal for ever.
 *
 * <p>The count is <b>distinct pairs against one cause</b>, and there is one
 * number rather than two settings. Counted per tick alone it would catch an
 * explosion — one typo, thousands of records at once — and miss a trickle: five
 * pairs a tick against a threshold of a hundred never stops a flow, while a day
 * of it collects thousands of stuck pairs behind a single incident row that does
 * not even stand out in a list. Counted cumulatively over the <em>open</em>
 * incidents it catches both, and resets itself when the cause closes, so there
 * is nothing to zero.
 */
class IncidentThresholdTest extends AbstractOperatorConsolePostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOON = Instant.parse("2026-09-05T12:00:00Z");

    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final List<String> stopped = new ArrayList<>();
    private final IncidentThreshold threshold = new OpenCauseThreshold(
            incidents,
            (flowId, reason, dsl) -> stopped.add(reason),
            Clock.fixed(NOON, ZoneOffset.UTC));

    @Test
    void oneCauseTouchingMorePairsThanAllowedStopsTheFlow() {
        UUID flowId = newFlow();
        raiseOn(flowId, 3, "titel");

        threshold.enforce(flowId, flowDeclaring("""
                ,"incidentThreshold": {"pairsPerCause": 2}"""), dsl());

        assertThat(stopped).singleElement()
                .satisfies(reason -> assertThat(reason).contains("FIELD_MISSING").contains("3"));
    }

    /**
     * OPS-11: the trickle. Each of these ticks adds one pair, none of them
     * exceeds anything on its own, and the flow still stops — because the count
     * that matters is what one cause is holding now, not what it added this
     * minute.
     */
    @Test
    void aTrickleBelowAnyOneTicksRateStopsTheFlowByWhatHasAccumulated() {
        UUID flowId = newFlow();
        JsonNode flow = flowDeclaring("""
                ,"incidentThreshold": {"pairsPerCause": 2}""");

        for (int tick = 1; tick <= 3; tick++) {
            raiseOn(flowId, 1, "titel");
            threshold.enforce(flowId, flow, dsl());
        }

        assertThat(stopped)
                .as("the third pair is what crosses it, and nothing had to remember the first two")
                .hasSize(1);
    }

    /** And the accumulated count resets itself when the cause closes. */
    @Test
    void closingTheCauseResetsWhatTheThresholdCounts() {
        UUID flowId = newFlow();
        List<UUID> pairIds = raiseOn(flowId, 2, "titel");
        JsonNode flow = flowDeclaring("""
                ,"incidentThreshold": {"pairsPerCause": 3}""");

        incidents.closeFor(dsl(), flowId, pairIds, NOON.plusSeconds(1), NOON);
        raiseOn(flowId, 2, "titel");
        threshold.enforce(flowId, flow, dsl());

        assertThat(stopped)
                .as("two open pairs, not four: a closed cause is not what the flow is breaking on")
                .isEmpty();
    }

    /**
     * OPS-11.2: an optional section whose absence means no threshold. A default
     * would turn a version upgrade into a change of behaviour in a running
     * deployment — flows beginning to stop on a number that appeared implicitly.
     */
    @Test
    void aFlowThatDeclaresNoThresholdNeverStopsItself() {
        UUID flowId = newFlow();
        raiseOn(flowId, 50, "titel");
        raiseFlowLevel(flowId);

        threshold.enforce(flowId, flowDeclaring(""), dsl());

        assertThat(stopped).isEmpty();
    }

    /**
     * OPS-11.3: a refusal that touches no record at all — rights on an
     * enumeration, a spent budget, a credential refused. The threshold counts
     * pairs and this has none, so counting is not the answer; repeating is not
     * one either.
     */
    @Test
    void aFlowLevelIncidentStopsTheFlowWithoutAnythingBeingCounted() {
        UUID flowId = newFlow();
        raiseFlowLevel(flowId);

        threshold.enforce(flowId, flowDeclaring("""
                ,"incidentThreshold": {"pairsPerCause": 1000}"""), dsl());

        assertThat(stopped).singleElement()
                .satisfies(reason -> assertThat(reason).contains("PERMISSION_DENIED"));
    }

    /** Two causes below the threshold each are two causes below the threshold. */
    @Test
    void causesAreCountedApartFromOneAnother() {
        UUID flowId = newFlow();
        raiseOn(flowId, 2, "titel");
        raiseOn(flowId, 2, "asignee");

        threshold.enforce(flowId, flowDeclaring("""
                ,"incidentThreshold": {"pairsPerCause": 3}"""), dsl());

        assertThat(stopped)
                .as("a flow is stopped by one cause it cannot get past, not by variety")
                .isEmpty();
    }

    private List<UUID> raiseOn(UUID flowId, int pairs, String field) {
        List<UUID> pairIds = new ArrayList<>();
        for (int i = 0; i < pairs; i++) {
            UUID pairId = newPair(flowId, "OWN-" + UUID.randomUUID());
            pairIds.add(pairId);
            incidents.raise(dsl(), RaisedIncident.onPair(
                    flowId, TASK, pairId, SideLabel.A, "OWN-1", null,
                    IncidentDetail.of(IncidentClassifier.FIELD_MISSING,
                            Map.of("nativeField", field))), NOON);
        }
        return pairIds;
    }

    private void raiseFlowLevel(UUID flowId) {
        incidents.raise(dsl(), RaisedIncident.onFlow(flowId, IncidentDetail.of(
                IncidentClassifier.PERMISSION_DENIED, Map.of("statusCode", "403"))), NOON);
    }

    private static JsonNode flowDeclaring(String flowLevelSections) {
        try {
            return MAPPER.readTree("""
                    {"sides": {"A": {"connector": "own-system", "own": true},
                               "B": {"connector": "jira"}},
                     "selections": {"task": {}}%s}""".formatted(flowLevelSections));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static FlowConfigEnvelope envelopeOf(JsonNode document) {
        return FlowConfigEnvelope.of(document);
    }
}
