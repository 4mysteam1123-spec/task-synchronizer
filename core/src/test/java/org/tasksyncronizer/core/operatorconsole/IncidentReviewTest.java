package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.InMemoryDeferredOperations;
import org.tasksyncronizer.core.pair.MutableClock;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 4.2–4.10: the two steps a tick gains, and the properties that make them
 * safe to put first in it (OPS-8, OPS-10, OPS-18).
 */
class IncidentReviewTest extends AbstractOperatorConsolePostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-05T12:00:00Z");
    private static final Instant NEVER = NOON.plus(Duration.ofHours(1));
    private static final long WAS = 1L;
    private static final long IS_NOW = 2L;
    private static final String OPERATOR = "operator";

    private final MutableClock clock = new MutableClock(NOON);
    private final PairLifecycle lifecycle =
            new PairLifecycle(clock, new InMemoryDeferredOperations());
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final ResolutionRepository resolutions = new ResolutionRepository();
    private final IncidentReview review = new StoredIncidentReview(
            incidents, resolutions, lifecycle, pairs,
            new RevisionReplayProgressRepository(), clock);

    /**
     * OPS-10.1: the flow's document was replaced, and the tick now runs under a
     * later version than the incidents were raised under. Nobody pressed
     * anything.
     */
    @Test
    void replacingTheDocumentPutsIncidentsRaisedUnderThePreviousVersionUpForRetry() {
        UUID flowId = newFlow();
        UUID pairId = stuckPairWithIncidentUnder(flowId, WAS, "titel");

        review.reevaluateOutdatedIncidents(flowId, IS_NOW, 10, NEVER, dsl());

        assertThat(pairs.find(dsl(), pairId).orElseThrow().state())
                .as("the pair is back at work without an operator action (D69)")
                .isEqualTo(PairState.SYNCED);
    }

    /** And is not offered again by the tick after it, having had its verdict. */
    @Test
    void anIncidentTheTickReachedAVerdictOnDropsOutOfTheQueue() {
        UUID flowId = newFlow();
        stuckPairWithIncidentUnder(flowId, WAS, "titel");

        assertThat(review.reevaluateOutdatedIncidents(flowId, IS_NOW, 10, NEVER, dsl())).isEqualTo(1);
        assertThat(review.reevaluateOutdatedIncidents(flowId, IS_NOW, 10, NEVER, dsl()))
                .as("stamped with the running version, it is not in the next tick's query")
                .isZero();
    }

    /**
     * OPS-10.2: one cause, many records, one press. The key is per pair, because
     * the threshold counts pairs — so a single typo is a row per affected record
     * and an operator must not have to answer each of them.
     */
    @Test
    void oneRetryOfACauseReleasesEveryPairThatCauseHolds() {
        UUID flowId = newFlow();
        UUID first = stuckPairWithIncidentUnder(flowId, IS_NOW, "titel");
        UUID second = stuckPairWithIncidentUnder(flowId, IS_NOW, "titel");
        UUID unrelated = stuckPairWithIncidentUnder(flowId, IS_NOW, "asignee");

        resolutions.accept(dsl(), Resolution.retryCause(
                anIncidentOf(flowId, first), flowId, OPERATOR), clock.instant());
        review.applyAcceptedDecisions(flowId, IS_NOW, 10, NEVER, dsl());

        assertThat(pairs.find(dsl(), first).orElseThrow().state()).isEqualTo(PairState.SYNCED);
        assertThat(pairs.find(dsl(), second).orElseThrow().state())
                .as("the same cause on another record is released by the same one action")
                .isEqualTo(PairState.SYNCED);
        assertThat(pairs.find(dsl(), unrelated).orElseThrow().state())
                .as("a different cause is a different decision")
                .isEqualTo(PairState.ERROR);
    }

    /**
     * OPS-26.3: a retry of a refused creation puts the pair back where the load's
     * pass takes it — PENDING, and still carrying the permit that says no
     * create that could have written was issued (PAIR-25.2, IL-21).
     */
    @Test
    void aRetryOfARefusedCreationPutsThePairBackCarryingItsPermit() {
        UUID flowId = newFlow();
        UUID pairId = lifecycle.createPending(dsl(),
                new org.tasksyncronizer.core.pair.EntityPairIdentity(flowId, TASK, null, "3558")).id();
        lifecycle.consumeCreatePermit(dsl(), pairId);
        lifecycle.refuseCreation(dsl(), pairId);
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId,
                org.tasksyncronizer.core.flowconfig.SideLabel.B, "3558", null,
                IncidentDetail.of(IncidentClassifier.CREATE_REFUSED,
                        java.util.Map.of("errorType", "CreateRefusedException"))).under(IS_NOW), NOON);
        resolutions.accept(dsl(), Resolution.retryCause(
                anIncidentOf(flowId, pairId), flowId, OPERATOR), clock.instant());

        review.applyAcceptedDecisions(flowId, IS_NOW, 10, NEVER, dsl());

        assertThat(pairs.find(dsl(), pairId).orElseThrow().state()).isEqualTo(PairState.PENDING);
        assertThat(pairs.createPermittedAt(dsl(), pairId)).isPresent();
    }

    /**
     * OPS-18.2: a cause holding more pairs than the tick's bound leaves the
     * decision pending, so the next tick takes the rest — rather than the tick
     * holding the flow's lock until the whole population is through.
     */
    @Test
    void aCauseTooLargeForOneTickIsFinishedByTheNext() {
        UUID flowId = newFlow();
        List<UUID> stuck = List.of(
                stuckPairWithIncidentUnder(flowId, IS_NOW, "titel"),
                stuckPairWithIncidentUnder(flowId, IS_NOW, "titel"),
                stuckPairWithIncidentUnder(flowId, IS_NOW, "titel"));
        resolutions.accept(dsl(), Resolution.retryCause(
                anIncidentOf(flowId, stuck.get(0)), flowId, OPERATOR), clock.instant());

        assertThat(review.applyAcceptedDecisions(flowId, IS_NOW, 2, NEVER, dsl())).isEqualTo(2);
        assertThat(resolutions.pending(dsl(), flowId, 100))
                .as("not marked done while part of its cause is untouched")
                .hasSize(1);

        assertThat(review.applyAcceptedDecisions(flowId, IS_NOW, 2, NEVER, dsl())).isEqualTo(1);
        assertThat(resolutions.pending(dsl(), flowId, 100)).isEmpty();
        assertThat(stuck).allSatisfy(pairId ->
                assertThat(pairs.find(dsl(), pairId).orElseThrow().state()).isEqualTo(PairState.SYNCED));
    }

    /**
     * OPS-18.1: one decision that cannot be applied costs one decision. Letting
     * it out would cancel the poll and the resumption of deferred pairs behind
     * it, on every tick, leaving one stack trace.
     */
    @Test
    void aDecisionThatCannotBeAppliedDoesNotCancelTheRest() {
        UUID flowId = newFlow();
        UUID broken = stuckPairWithIncidentUnder(flowId, IS_NOW, "asignee");
        UUID sound = stuckPairWithIncidentUnder(flowId, IS_NOW, "titel");

        // A revision skip that names no revision — a row written around the
        // surface, which refuses one (D115). It fails on the progress write.
        dsl().execute("""
                insert into resolution (id, incident_id, flow_id, action, detail, actor, created_at)
                values (?, ?, ?, 'SKIP_REVISION', '{}'::jsonb, ?, now())""",
                UUID.randomUUID(), anIncidentOf(flowId, broken), flowId, OPERATOR);
        resolutions.accept(dsl(), Resolution.retryCause(
                anIncidentOf(flowId, sound), flowId, OPERATOR), clock.instant().plusSeconds(1));

        review.applyAcceptedDecisions(flowId, IS_NOW, 10, NEVER, dsl());

        assertThat(pairs.find(dsl(), sound).orElseThrow().state())
                .as("the decision after the broken one was still applied")
                .isEqualTo(PairState.SYNCED);
        assertThat(resolutions.pending(dsl(), flowId, 100))
                .as("neither is left to be retried on the operator's behalf for ever")
                .isEmpty();
    }

    /**
     * OPS-8.2: nothing applies a decision but a tick, so a stopped flow's
     * decisions wait — which is what the console has to say rather than showing
     * them as done.
     */
    @Test
    void aDecisionOfAFlowWhoseTicksDoNotRunStaysPending() {
        UUID flowId = newFlow();
        UUID pairId = stuckPairWithIncidentUnder(flowId, IS_NOW, "titel");

        resolutions.accept(dsl(), Resolution.retryCause(
                anIncidentOf(flowId, pairId), flowId, OPERATOR), clock.instant());

        assertThat(resolutions.pending(dsl(), flowId, 100)).hasSize(1);
        assertThat(pairs.find(dsl(), pairId).orElseThrow().state()).isEqualTo(PairState.ERROR);
    }

    /** OPS-10.3: a re-evaluation that reached no verdict is offered again. */
    @Test
    void anIncidentWhoseReevaluationFailedIsNotStamped() {
        UUID flowId = newFlow();
        UUID pairId = stuckPairWithIncidentUnder(flowId, WAS, "titel");
        // The pair is gone from under the incident: the retry cannot reach a
        // verdict about it.
        dsl().execute("delete from sync_incident where pair_id = ?", pairId);
        UUID orphaned = incidentWithNoPair(flowId);

        review.reevaluateOutdatedIncidents(flowId, IS_NOW, 10, NEVER, dsl());

        assertThat(incidents.find(dsl(), orphaned)).hasValueSatisfying(incident ->
                assertThat(incident.configVersion())
                        .as("a flow-level incident has no pair to retry, which is still a verdict")
                        .isEqualTo(IS_NOW));
    }

    /**
     * The way out of a flow-level incident, and the only one there is.
     *
     * <p>Closing follows a pair going through (OPS-9), and a flow-level incident
     * names no pair — {@code closeFor}'s {@code pair_id IN (…)} can never match
     * one. Left as it was, the first transient 429 or 403 took a flow out of
     * service permanently: the threshold stops the flow while such a row is
     * open (OPS-11.3), so every Start was undone by the next execution, with no
     * way back through the API, the shell or the runbook.
     */
    @Test
    void aDecisionOnAFlowLevelIncidentClosesIt() {
        UUID flowId = newFlow();
        UUID incidentId = incidentWithNoPair(flowId);

        resolutions.accept(dsl(), Resolution.retryCause(incidentId, flowId, OPERATOR),
                clock.instant());
        review.applyAcceptedDecisions(flowId, IS_NOW, 10, NEVER, dsl());

        assertThat(incidents.open(dsl(), flowId))
                .as("nothing else could ever close it, and the threshold stops the flow while it"
                        + " is open")
                .isEmpty();
        assertThat(incidents.find(dsl(), incidentId)).hasValueSatisfying(incident -> {
            assertThat(incident.open()).isFalse();
            assertThat(incident.closedAt()).isNotNull();
        });
    }

    /** And a configuration edit closes one too, which is the whole of what the pull can do for it. */
    @Test
    void aFlowLevelIncidentRaisedUnderAnEarlierVersionIsClosedByTheReevaluation() {
        UUID flowId = newFlow();
        incidentWithNoPair(flowId);

        review.reevaluateOutdatedIncidents(flowId, IS_NOW, 10, NEVER, dsl());

        assertThat(incidents.open(dsl(), flowId)).isEmpty();
    }

    /**
     * A decision does not close a pair's incident: what closes that is the pair
     * going through (OPS-9). Told apart from the case above by the pair, which
     * is the whole of the difference.
     */
    @Test
    void aDecisionOnAPairIncidentLeavesItOpen() {
        UUID flowId = newFlow();
        UUID pairId = stuckPairWithIncidentUnder(flowId, IS_NOW, "titel");

        resolutions.accept(dsl(), Resolution.retryCause(
                anIncidentOf(flowId, pairId), flowId, OPERATOR), clock.instant());
        review.applyAcceptedDecisions(flowId, IS_NOW, 10, NEVER, dsl());

        assertThat(incidents.open(dsl(), flowId))
                .as("the pair is back at work; whether the fix took is what the next pass says")
                .hasSize(1);
    }

    /**
     * The queue is bounded in the query, not in the loop: a stopped flow goes on
     * accepting decisions (OPS-8.2), so the first tick after a Start meets the
     * whole backlog — under the flow's advisory lock.
     */
    @Test
    void theTickReadsNoMoreDecisionsThanItsBudget() {
        UUID flowId = newFlow();
        for (int i = 0; i < 5; i++) {
            UUID pairId = stuckPairWithIncidentUnder(flowId, IS_NOW, "field-" + i);
            resolutions.accept(dsl(), Resolution.retryCause(
                    anIncidentOf(flowId, pairId), flowId, OPERATOR),
                    clock.instant().plusSeconds(i));
        }

        assertThat(resolutions.pending(dsl(), flowId, 2))
                .as("the bound reaches the query rather than the loop")
                .hasSize(2);
        assertThat(review.applyAcceptedDecisions(flowId, IS_NOW, 2, NEVER, dsl()))
                .isLessThanOrEqualTo(2);
        assertThat(resolutions.pending(dsl(), flowId, 100))
                .as("the rest are the next tick's")
                .hasSize(3);
    }

    private UUID incidentWithNoPair(UUID flowId) {
        incidents.raise(dsl(), RaisedIncident.onFlow(flowId, IncidentDetail.of(
                        IncidentClassifier.PERMISSION_DENIED, Map.of("statusCode", "403")))
                .under(WAS), clock.instant());
        return incidents.open(dsl(), flowId).get(0).id();
    }

    /** A pair stuck in ERROR with an open incident about {@code field}. */
    private UUID stuckPairWithIncidentUnder(UUID flowId, long version, String field) {
        UUID pairId = newPair(flowId, "OWN-" + UUID.randomUUID());
        canonize(pairId);
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
        lifecycle.transition(dsl(), pairId, PairState.ERROR);
        incidents.raise(dsl(), RaisedIncident.onPair(
                        flowId, TASK, pairId, SideLabel.A, "OWN-1", null,
                        IncidentDetail.of(IncidentClassifier.FIELD_MISSING,
                                Map.of("nativeField", field)))
                .under(version), clock.instant());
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
