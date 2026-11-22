package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 8 (OPS-15, D58, N9): the numbers an alert is written against, published
 * to the pipeline the deployment already has.
 *
 * <p>The rate is measured where a cause fires rather than derived from the
 * table, and that is not duplication. The table collapses repeats into one row —
 * which is what keeps it readable (OPS-4) — so a row count says nothing about
 * whether a fix took, while a rate falling to zero says it plainly.
 */
class IncidentObservabilityTest extends AbstractOperatorConsolePostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOON = Instant.parse("2026-09-05T12:00:00Z");

    private final MeterRegistry meters = new SimpleMeterRegistry();
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final IncidentIntake intake = new StoringIncidentIntake(
            incidents, new FlowConfigRepository(), IncidentMetrics.micrometer(meters),
            Clock.fixed(NOON, ZoneOffset.UTC));

    @Test
    void everyFiringIsCountedEvenWhereTheTableKeepsOneRow() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-1");

        intake.raise(dsl(), incidentOn(flowId, pairId));
        intake.raise(dsl(), incidentOn(flowId, pairId));
        intake.raise(dsl(), incidentOn(flowId, pairId));

        assertThat(incidents.open(dsl(), flowId))
                .as("one row, as OPS-4 requires")
                .hasSize(1);
        assertThat(meters.get("sync_incident.raised")
                .tag("flow", flowId.toString())
                .tag("classifier", "FIELD_MISSING")
                .counter().count())
                .as("and three firings, which is what an alert on a rate needs")
                .isEqualTo(3);
    }

    /**
     * OPS-6.2: the D30 alert on a wait past its TTL rides the same pipeline,
     * from the stored incident — not from whichever capability noticed first.
     */
    @Test
    void theDependencyTimeoutAlertTravelsTheSamePipeline() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-1");

        intake.raise(dsl(), RaisedIncident.onPair(
                flowId, TASK, pairId, SideLabel.A, "OWN-1", null,
                IncidentDetail.of(IncidentClassifier.DEPENDENCY_TIMEOUT,
                        Map.of("identifier", "parent:EXT-9"))));

        assertThat(meters.get("sync_incident.raised")
                .tag("classifier", "DEPENDENCY_TIMEOUT").counter().count()).isEqualTo(1);
    }

    /**
     * N9: the number the threshold is compared against is published whether or
     * not it trips, so an operator can watch it climb and act before it is
     * reached — which is the difference between an alert and a post-mortem.
     */
    @Test
    void theNumberTheThresholdWatchesIsPublishedOnEveryEvaluation() {
        UUID flowId = newFlow();
        new FlowConfigRepository().save(dsl(), flowId, document(), 0);
        intake.raise(dsl(), incidentOn(flowId, newPair(flowId, "OWN-1")));
        intake.raise(dsl(), incidentOn(flowId, newPair(flowId, "OWN-2")));

        new OpenCauseThreshold(incidents, FlowStopping.none(), IncidentMetrics.micrometer(meters),
                Clock.fixed(NOON, ZoneOffset.UTC)).enforce(flowId, document(), dsl());

        assertThat(meters.get("sync_incident.worst_cause_pairs")
                .tag("flow", flowId.toString()).gauge().value())
                .as("two pairs against a threshold of ten: nothing has tripped, and that is"
                        + " precisely when the number is worth having")
                .isEqualTo(2);
    }

    /**
     * And it goes on being published: the gauge is registered once and then
     * written into.
     *
     * <p>{@code registry.gauge(name, tags, number)} holds a <em>weak</em>
     * reference to the boxed value and the registry de-duplicates by meter id,
     * so a second call is dropped and the graph sits on the first number
     * published for ever — or reads NaN once that {@code Integer} is collected.
     * The cause climbing towards the threshold while the graph shows two is the
     * exact picture this metric exists to prevent.
     */
    @Test
    void theNumberKeepsMovingAfterTheFirstEvaluation() {
        UUID flowId = newFlow();
        new FlowConfigRepository().save(dsl(), flowId, document(), 0);
        IncidentThreshold threshold = new OpenCauseThreshold(
                incidents, FlowStopping.none(), IncidentMetrics.micrometer(meters),
                Clock.fixed(NOON, ZoneOffset.UTC));

        intake.raise(dsl(), incidentOn(flowId, newPair(flowId, "OWN-1")));
        threshold.enforce(flowId, document(), dsl());
        intake.raise(dsl(), incidentOn(flowId, newPair(flowId, "OWN-2")));
        intake.raise(dsl(), incidentOn(flowId, newPair(flowId, "OWN-3")));
        threshold.enforce(flowId, document(), dsl());

        assertThat(meters.get("sync_incident.worst_cause_pairs")
                .tag("flow", flowId.toString()).gauge().value())
                .as("the second evaluation is what the graph shows, not the first")
                .isEqualTo(3);
    }

    private static RaisedIncident incidentOn(UUID flowId, UUID pairId) {
        return RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A, "OWN-1", null,
                IncidentDetail.of(IncidentClassifier.FIELD_MISSING, Map.of("nativeField", "titel")));
    }

    private static com.fasterxml.jackson.databind.JsonNode document() {
        try {
            return MAPPER.readTree("""
                    {"sides": {"A": {"connector": "own-system", "own": true},
                               "B": {"connector": "jira"}},
                     "selections": {"task": {}},
                     "incidentThreshold": {"pairsPerCause": 10}}""");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
