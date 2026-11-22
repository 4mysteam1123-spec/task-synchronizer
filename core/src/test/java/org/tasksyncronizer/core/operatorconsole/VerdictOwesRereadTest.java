package org.tasksyncronizer.core.operatorconsole;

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

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A verdict on a pair's incident owes a re-read rather than moving a state
 * (OPS-10, D150): both the operator's decision and D69's pull.
 *
 * <p>What issue #92 measured: 33 pairs under one {@code VALUE_NOT_MAPPED}
 * stayed open after an applied {@code RETRY_CAUSE}, because the pairs were in
 * {@code SYNCED} — the unmapped field drops out of the canon and the rest
 * travels — and the fan-out read «stuck» off the pair's state.
 */
class VerdictOwesRereadTest extends AbstractOperatorConsolePostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-26T12:00:00Z");
    private static final Instant NEVER = NOON.plus(Duration.ofHours(1));
    private static final long WAS = 1L;
    private static final long IS_NOW = 2L;
    private static final String OPERATOR = "operator";

    private final MutableClock clock = new MutableClock(NOON);
    private final PairLifecycle lifecycle = new PairLifecycle(clock, new InMemoryDeferredOperations());
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final ResolutionRepository resolutions = new ResolutionRepository();
    private final RevisionReplayProgressRepository replayProgress = new RevisionReplayProgressRepository();
    private final IncidentReview review = new StoredIncidentReview(
            incidents, resolutions, lifecycle, pairs, replayProgress, clock);

    @Test
    @DisplayName("OPS-10.6: a retry of a cause that did not stop its pairs owes every one of them a re-read")
    void aRetryOfACauseThatStoppedNothingOwesTheWholeCause() {
        UUID flowId = newFlow();
        List<UUID> held = new ArrayList<>();
        for (int i = 0; i < 33; i++) {
            held.add(unmappedOnASyncedPair(flowId, "EXT-" + i, IS_NOW));
        }

        resolutions.accept(dsl(), Resolution.retryCause(anIncidentOf(flowId, held.get(0)), flowId, OPERATOR), NOON);
        review.applyAcceptedDecisions(flowId, IS_NOW, 5, NEVER, dsl());

        assertThat(held).allSatisfy(pair ->
                assertThat(pairs.rereadOwed(dsl(), pair, SideLabel.B))
                        .as("owing is one statement and no external call, so it needs no share of the"
                                + " decision budget")
                        .contains(NOON));
        assertThat(resolutions.pending(dsl(), flowId, 10))
                .as("applied once the debts are set, not once the records are read")
                .isEmpty();
        assertThat(incidents.open(dsl(), flowId))
                .as("the outcome is the incidents' state, closed by the pair going through (OPS-9)")
                .hasSize(33);
    }

    @Test
    @DisplayName("OPS-10.7: a retried pair in ERROR goes back to SYNCED owing a re-read, its incident open")
    void aStuckPairIsRetriedAndOwes() {
        UUID flowId = newFlow();
        UUID pairId = unmappedOnASyncedPair(flowId, "EXT-1", IS_NOW);
        lifecycle.transition(dsl(), pairId, PairState.ERROR);

        resolutions.accept(dsl(), Resolution.retryCause(anIncidentOf(flowId, pairId), flowId, OPERATOR), NOON);
        review.applyAcceptedDecisions(flowId, IS_NOW, 5, NEVER, dsl());

        assertThat(pairs.find(dsl(), pairId).orElseThrow().state()).isEqualTo(PairState.SYNCED);
        assertThat(pairs.rereadOwed(dsl(), pairId, SideLabel.B)).contains(NOON);
        assertThat(incidents.open(dsl(), flowId)).hasSize(1);
    }

    @Test
    @DisplayName("OPS-10.8: the pull owes the pair of every incident it re-evaluates")
    void thePullOwesAReread() {
        UUID flowId = newFlow();
        UUID pairId = unmappedOnASyncedPair(flowId, "EXT-1", WAS);

        review.reevaluateOutdatedIncidents(flowId, IS_NOW, 10, NEVER, dsl());

        assertThat(pairs.rereadOwed(dsl(), pairId, SideLabel.B))
                .as("stamped with the running version, the incident drops out of the pull for good; without"
                        + " a debt nothing would ever read the record again")
                .contains(NOON);
        assertThat(incidents.find(dsl(), anIncidentOf(flowId, pairId)).orElseThrow().configVersion())
                .isEqualTo(IS_NOW);
    }

    @Test
    @DisplayName("OPS-10.9: a cause with an executor of its own owes no re-read")
    void aCauseWithItsOwnExecutorOwesNothing() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "EXT-1");
        canonize(pairId);
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.B, "EXT-1", null,
                IncidentDetail.of(IncidentClassifier.COMMENT_TRANSFER_REFUSED,
                        Map.of("errorType", "ConnectorException"))).under(IS_NOW), NOON);

        resolutions.accept(dsl(), Resolution.retryCause(anIncidentOf(flowId, pairId), flowId, OPERATOR), NOON);
        review.applyAcceptedDecisions(flowId, IS_NOW, 5, NEVER, dsl());

        assertThat(pairs.rereadOwed(dsl(), pairId, SideLabel.B))
                .as("the comment job asks its own question again (CMT-10)")
                .isEmpty();
        assertThat(resolutions.pending(dsl(), flowId, 10)).isEmpty();
    }

    @Test
    @DisplayName("OPS-10.10: skipping a revision owes the source side of that pair a re-read, and only it")
    void aSkipOwesTheSourceSideOfItsOwnPair() {
        UUID flowId = newFlow();
        UUID skipped = blockedReplay(flowId, "EXT-1");
        UUID alike = blockedReplay(flowId, "EXT-2");

        resolutions.accept(dsl(), Resolution.skipRevision(
                anIncidentOf(flowId, skipped), flowId, OPERATOR, "r4"), NOON);
        review.applyAcceptedDecisions(flowId, IS_NOW, 5, NEVER, dsl());

        assertThat(pairs.find(dsl(), skipped).orElseThrow().state()).isEqualTo(PairState.SYNCED);
        assertThat(pairs.rereadOwed(dsl(), skipped, SideLabel.A))
                .as("the batch resumes when the source record reaches the applying half (RR-5)")
                .contains(NOON);
        assertThat(pairs.rereadOwed(dsl(), alike, SideLabel.A)).isEmpty();
    }

    @Test
    @DisplayName("OPS-10: a retry of a blocked replay owes the source side of every pair of the cause")
    void aRetryOfABlockedReplayOwes() {
        UUID flowId = newFlow();
        UUID first = blockedReplay(flowId, "EXT-1");
        UUID second = blockedReplay(flowId, "EXT-2");

        resolutions.accept(dsl(), Resolution.retryCause(anIncidentOf(flowId, first), flowId, OPERATOR), NOON);
        review.applyAcceptedDecisions(flowId, IS_NOW, 5, NEVER, dsl());

        assertThat(List.of(first, second)).allSatisfy(pair ->
                assertThat(pairs.rereadOwed(dsl(), pair, SideLabel.A)).contains(NOON));
    }

    private UUID unmappedOnASyncedPair(UUID flowId, String externalId, long version) {
        UUID pairId = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, "A-" + externalId, externalId)).id();
        canonize(pairId);
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.B,
                "A-" + externalId, externalId,
                IncidentDetail.of(IncidentClassifier.VALUE_NOT_MAPPED,
                        Map.of("value", "Blocked", "canonField", "status"))).under(version), NOON);
        return pairId;
    }

    private UUID blockedReplay(UUID flowId, String externalId) {
        UUID pairId = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, externalId, "B-" + externalId)).id();
        canonize(pairId);
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
        lifecycle.transition(dsl(), pairId, PairState.NEEDS_ATTENTION);
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A,
                externalId, "B-" + externalId,
                IncidentDetail.of(IncidentClassifier.REVISION_REPLAY_BLOCKED,
                        Map.of("revision", "r4", "errorType", "TargetDiverged"))).under(IS_NOW), NOON);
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
