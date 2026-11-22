package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.InMemoryDeferredOperations;
import org.tasksyncronizer.core.pair.MutableClock;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Section 7 of {@code entity-restore}: an {@code ENTITY_RESTORED} reports a
 * restore that happened, so what closes it is somebody reading it — never the
 * pair going through, which is exactly what follows a restore (RST-9, OPS-9,
 * OPS-10).
 */
class RestoredIncidentTest extends AbstractOperatorConsolePostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-30T12:00:00Z");
    private static final Instant NEVER = NOON.plus(Duration.ofHours(1));
    private static final long WAS = 1L;
    private static final long IS_NOW = 2L;

    private final MutableClock clock = new MutableClock(NOON);
    private final PairLifecycle lifecycle = new PairLifecycle(clock, new InMemoryDeferredOperations());
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final ResolutionRepository resolutions = new ResolutionRepository();
    private final IncidentReview review = new StoredIncidentReview(
            incidents, resolutions, lifecycle, pairs, new RevisionReplayProgressRepository(), clock);

    @Test
    @DisplayName("RST-9.2, OPS-9.8: the pair going through does not close it")
    void aPairGoingThroughLeavesItOpen() {
        UUID flowId = newFlow();
        UUID pairId = restored(flowId, "EXT-1", IS_NOW);

        incidents.closeFor(dsl(), flowId, List.of(pairId), NOON.plusSeconds(1), NOON.plusSeconds(1));

        assertThat(incidents.open(dsl(), flowId))
                .as("closed by the pass, it would live one tick: the pass is what follows a restore")
                .hasSize(1);
    }

    @Test
    @DisplayName("RST-9.3, OPS-9.8: one RETRY_CAUSE — 'read' — closes every row of the cause, owing no re-read")
    void aRetryOfTheCauseClosesEveryRow() {
        UUID flowId = newFlow();
        UUID first = restored(flowId, "EXT-1", IS_NOW);
        UUID second = restored(flowId, "EXT-2", IS_NOW);

        resolutions.accept(dsl(), Resolution.retryCause(anIncidentOf(flowId, first), flowId, "operator"), NOON);
        review.applyAcceptedDecisions(flowId, IS_NOW, 5, NEVER, dsl());

        assertThat(incidents.open(dsl(), flowId)).isEmpty();
        assertThat(List.of(first, second)).allSatisfy(pair -> {
            assertThat(pairs.rereadsOwed(dsl(), pair)).as("there is nothing to carry out").isEmpty();
            assertThat(pairs.find(dsl(), pair).orElseThrow().state()).isEqualTo(PairState.SYNCED);
        });
        assertThat(resolutions.pending(dsl(), flowId, 10)).isEmpty();
    }

    @Test
    @DisplayName("OPS-10.11: an edit of the document does not mean anybody read about the new numbers")
    void thePullDoesNotOfferIt() {
        UUID flowId = newFlow();
        UUID pairId = restored(flowId, "EXT-1", WAS);

        review.reevaluateOutdatedIncidents(flowId, IS_NOW, 10, NEVER, dsl());

        assertThat(incidents.open(dsl(), flowId)).singleElement().satisfies(incident ->
                assertThat(incident.configVersion()).as("not offered, so not stamped either").isEqualTo(WAS));
        assertThat(pairs.rereadsOwed(dsl(), pairId)).isEmpty();
    }

    @Test
    @DisplayName("RST-9.4: more restores than the flow's threshold stop it")
    void manyRestoresStopTheFlow() throws IOException {
        UUID flowId = newFlow();
        for (int i = 0; i < 3; i++) {
            restored(flowId, "EXT-" + i, IS_NOW);
        }
        List<String> stopped = new ArrayList<>();

        new OpenCauseThreshold(incidents, (flow, reason, dsl) -> stopped.add(reason), clock)
                .enforce(flowId, new ObjectMapper().readTree("""
                        {"incidentThreshold": {"pairsPerCause": 2}}"""), dsl());

        assertThat(stopped).singleElement().satisfies(reason -> assertThat(reason).contains("ENTITY_RESTORED"));
    }

    @Test
    @DisplayName("OPS-10: a tombstone owes no re-read — the poll tick and reconciliation find a returned record themselves")
    void aTombstoneOwesNothing() {
        UUID flowId = newFlow();
        UUID pairId = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, "A-1", "EXT-1")).id();
        canonize(pairId);
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
        lifecycle.markDeleted(dsl(), pairId);
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.B, "EXT-1", "A-1",
                IncidentDetail.of(IncidentClassifier.DELETE_CONTESTED,
                        Map.of("errorType", "RecordReturned"))).under(IS_NOW), NOON);

        resolutions.accept(dsl(), Resolution.retryCause(anIncidentOf(flowId, pairId), flowId, "operator"), NOON);
        review.applyAcceptedDecisions(flowId, IS_NOW, 5, NEVER, dsl());

        assertThat(pairs.find(dsl(), pairId).orElseThrow().state()).isEqualTo(PairState.DELETED);
        assertThat(pairs.rereadsOwed(dsl(), pairId)).isEmpty();
    }

    private UUID restored(UUID flowId, String externalId, long version) {
        UUID pairId = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, "A-" + externalId, externalId)).id();
        canonize(pairId);
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A,
                "A-" + externalId, externalId,
                IncidentDetail.of(IncidentClassifier.ENTITY_RESTORED,
                        Map.of("side", "A", "errorType", "MasterRestore"))).under(version), NOON);
        return pairId;
    }

    private UUID anIncidentOf(UUID flowId, UUID pairId) {
        return incidents.open(dsl(), flowId).stream()
                .filter(incident -> pairId.equals(incident.pairId()))
                .findFirst()
                .orElseThrow()
                .id();
    }
}
