package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.InitialLoadBatchHandler;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentClosing;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.operatorconsole.PairIncidentClosing;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.Resolution;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;
import org.tasksyncronizer.core.operatorconsole.StoredIncidentReview;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.selection.FlowSelection;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What a poll cycle owes the incident store however it ends (OPS-9, OPS-11) —
 * and what a decision applied inside it must <em>not</em> be taken to prove.
 *
 * <p>Both claims are about the order and the failure boundary of one method, so
 * neither is visible to a test of {@code PairIncidentClosing} or of
 * {@code OpenCauseThreshold} on their own: each of those was, and stayed,
 * green while the cycle around them did the wrong thing.
 */
class PollCycleIncidentBookkeepingTest extends AbstractChangeDetectionPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final String SCOPE = InitialLoadBatchHandler.DEFAULT_SCOPE;
    private static final Instant NOON = Instant.parse("2026-09-04T12:00:00Z");
    private static final String OPERATOR = "operator";

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final ResolutionRepository resolutions = new ResolutionRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    /**
     * One clock for the pairs and for the cycle, and one that moves.
     *
     * <p>"This job put the pair right" is read off {@code state_entered_at}
     * against the moment the closing session opened, so a frozen clock makes
     * "before the session" and "after it" the same instant and the ordering
     * under test unobservable. This ticks a millisecond per reading, which is
     * what a real clock does across two database round trips.
     */
    private final TickingClock clock = new TickingClock(NOON);
    private final PairLifecycle lifecycle =
            new PairLifecycle(clock, DeferredOperations.unavailable());
    private final List<String> stopped = new ArrayList<>();

    /**
     * The threshold exists for a refusal at the level of the flow (OPS-11.3),
     * and a refusal at the level of the flow is exactly what makes the cycle
     * throw. Reached only on the normal returns, it never fires for the case it
     * was introduced to stop.
     */
    @Test
    void aCycleThatDiesOnARefusalStillClosesAndStillEnforces() {
        UUID flowId = flowWith("""
                {"changeDetection": {}}""", """
                "incidentThreshold": {"pairsPerCause": 1},""");
        UUID mended = stuckPairWithAnIncident(flowId, "OWN-1");
        stuckPairWithAnIncident(flowId, "OWN-2");
        stuckPairWithAnIncident(flowId, "OWN-3");
        // One pair is put right and the cycle then dies: that pair's incident is
        // as closed as any other's, and the threshold is owed its look at what
        // is left.
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        assertThatThrownBy(() -> cycle(external, record -> {
            lifecycle.retry(dsl(), mended);
            throw new IllegalStateException("the external system refused the flow's credential");
        }).run(flowId, dsl())).isInstanceOf(IllegalStateException.class);

        assertThat(incidents.open(dsl(), flowId))
                .as("the pair went through before the cycle died; its incident closes with it")
                .hasSize(2);
        assertThat(stopped)
                .as("a threshold that only runs on the normal returns never fires for the failure"
                        + " it exists for")
                .singleElement()
                .satisfies(reason -> assertThat(reason).contains("FIELD_MISSING").contains("2"));
    }

    /**
     * OPS-9 from the other side: a {@code RETRY_CAUSE} moves a pair with a
     * snapshot from {@code ERROR} back to {@code SYNCED} and stamps its
     * {@code state_entered_at}. Read by a closing session opened before the
     * decision was applied, that stamp says "went through during this job" — and
     * the operator is told their fix worked in a cycle where nothing was
     * re-applied to the record at all.
     */
    @Test
    void aRetryAppliedByTheCycleDoesNotByItselfCloseTheIncident() {
        UUID flowId = flowWith("""
                {"changeDetection": {}}""", "");
        UUID pairId = stuckPairWithAnIncident(flowId, "OWN-1");
        resolutions.accept(dsl(), Resolution.retryCause(anIncidentOf(flowId), flowId, OPERATOR), NOON);

        cycle(PollingFakeConnector.empty(), record -> { }).run(flowId, dsl());

        assertThat(pairs.find(dsl(), pairId).orElseThrow().state())
                .as("the decision was applied: the pair is back at work")
                .isEqualTo(PairState.SYNCED);
        assertThat(incidents.open(dsl(), flowId))
                .as("what closes it is the pass that carries the record through, not the retry")
                .hasSize(1);
    }

    private UUID stuckPairWithAnIncident(UUID flowId, String externalId) {
        UUID pairId = pairs.createPending(
                        dsl(), new EntityPairIdentity(flowId, TASK, externalId, null), NOON)
                .id();
        // A pair that has been created: what makes PairLifecycle.retry choose
        // SYNCED rather than PENDING (PAIR-24), which is the whole subject of
        // the second test here.
        new org.tasksyncronizer.core.canon.EntityPairSnapshotRepository(dsl()).save(
                org.tasksyncronizer.core.canon.EntityPairSnapshot.of(pairId,
                        new org.tasksyncronizer.core.canon.CanonEntity(externalId, TASK, NOON, false,
                                Map.of(), Map.of("title",
                                        com.fasterxml.jackson.databind.node.TextNode.valueOf("an issue")),
                                1)));
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
        lifecycle.transition(dsl(), pairId, PairState.ERROR);
        incidents.raise(dsl(), RaisedIncident.onPair(
                flowId, TASK, pairId, SideLabel.A, externalId, null,
                IncidentDetail.of(IncidentClassifier.FIELD_MISSING, Map.of("nativeField", "titel")))
                // Under the version the flow is running: raised under an older
                // one, the D69 pull would put the pair back to work by itself
                // and the test would be about that instead.
                .under(configs.versionOf(dsl(), flowId).orElseThrow()),
                NOON);
        return pairId;
    }

    private UUID anIncidentOf(UUID flowId) {
        return incidents.open(dsl(), flowId).stream().map(SyncIncident::id).findFirst().orElseThrow();
    }

    private PollMergeCycle cycle(
            PollingFakeConnector external, java.util.function.Consumer<LoadedRecordOf> onRecord) {

        Connectors connectors =
                Connectors.of(Map.of("own-system", PollingFakeConnector.empty(), "jira", external));
        return new PollMergeCycle(
                configs,
                connectors,
                new WatermarkRepository(),
                new LoadProgressRepository(),
                pairs,
                (record, context) -> {
                    onRecord.accept(new LoadedRecordOf(record.entity().id()));
                    return false;
                },
                PollBudget.of(100, Duration.ofHours(1)),
                new SkippedPairSweep(connectors, lifecycle, (ctx, incident) -> { }, clock),
                new StoredIncidentReview(incidents, resolutions, lifecycle, pairs,
                        new RevisionReplayProgressRepository(), clock),
                new PairIncidentClosing(incidents, pairs, clock),
                threshold(),
                ChangeDetectionMetrics.none(),
                clock);
    }

    /** Only the record's id is needed here; the sink's own contract is other tests'. */
    private record LoadedRecordOf(String id) {
    }

    /**
     * The real threshold over the real store, with the stop recorded rather than
     * performed: what is under test is whether the cycle asks it at all.
     */
    private IncidentThreshold threshold() {
        return new org.tasksyncronizer.core.operatorconsole.OpenCauseThreshold(
                incidents,
                (flowId, reason, dsl) -> stopped.add(reason),
                clock);
    }

    private UUID flowWith(String selectionSections, String flowSections) {
        UUID flowId = newFlow();
        JsonNode document = document(selectionSections, flowSections);
        configs.save(dsl(), flowId, document, 0);
        new LoadProgressRepository().commit(dsl(), flowId, TASK, SideLabel.B, SCOPE,
                scopeOf(document), Optional.empty());
        return flowId;
    }

    private static ScopeDescriptor scopeOf(JsonNode document) {
        return FlowSelection.of(FlowConfigEnvelope.of(document), TASK).scopeFor(SideLabel.B);
    }

    private static JsonNode document(String selectionSections, String flowSections) {
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 %s
                 "selections": {"task": %s}}""".formatted(flowSections, selectionSections));
    }

    /** A clock that advances a millisecond every time it is read. */
    private static final class TickingClock extends Clock {

        private Instant now;

        private TickingClock(Instant from) {
            this.now = from;
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            now = now.plusMillis(1);
            return now;
        }
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
