package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.InMemoryDeferredOperations;
import org.tasksyncronizer.core.pair.MutableClock;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 4.1 (OPS-9): an incident closes when the pair behind it actually goes
 * through, and never when the operator's decision is merely accepted.
 *
 * <p>Closed on insertion, a fix that did not work would close one row and open
 * a second under a new id — which an operator reads as a new problem rather
 * than as their own fix not having taken. That is the "wave of very similar
 * incidents right after a correction" risk in its sharpest form, so the
 * ordering here is load-bearing rather than a nicety.
 *
 * <p>Closing follows <em>any</em> successful pass, not only one a retry caused:
 * an incident whose cause was fixed and whose pair was then processed by an
 * ordinary poll — its record changed by itself — would otherwise stay open for
 * ever and keep counting towards the threshold.
 */
class IncidentClosingTest extends AbstractOperatorConsolePostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-05T12:00:00Z");

    private final MutableClock clock = new MutableClock(NOON);
    private final PairLifecycle lifecycle =
            new PairLifecycle(clock, new InMemoryDeferredOperations());
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final IncidentClosing closing = new PairIncidentClosing(incidents, pairs, clock);

    @Test
    void aPairThatWentThroughDuringTheJobHasItsIncidentClosed() {
        UUID flowId = newFlow();
        UUID pairId = stuckPairWithAnIncident(flowId);

        IncidentClosing.Session session = closing.open(dsl(), flowId);
        clock.advance(Duration.ofSeconds(1));
        lifecycle.retry(dsl(), pairId);
        session.closeWhatWentThrough(dsl());

        assertThat(incidents.open(dsl(), flowId)).isEmpty();
    }

    @Test
    void aPairStillStuckKeepsItsIncidentOpenAndTheCountGrows() {
        UUID flowId = newFlow();
        UUID pairId = stuckPairWithAnIncident(flowId);

        IncidentClosing.Session session = closing.open(dsl(), flowId);
        clock.advance(Duration.ofSeconds(1));
        // The re-evaluation hit the same refusal.
        incidents.raise(dsl(), incidentOn(flowId, pairId), clock.instant());
        session.closeWhatWentThrough(dsl());

        assertThat(incidents.open(dsl(), flowId)).singleElement().satisfies(incident -> {
            assertThat(incident.occurrences())
                    .as("a failed fix moves the count, and creates no second incident")
                    .isEqualTo(2);
            assertThat(incident.open()).isTrue();
        });
    }

    /**
     * The pair reached a healthy state before this job began, so this job did
     * not put it there. Closing on that would report an incident as dealt with
     * on the strength of something else's work — and the incident is about a
     * cause that may still be live.
     */
    @Test
    void aPairThatWasAlreadyHealthyBeforeTheJobIsNotClosedByIt() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-1");
        canonizedSynced(pairId);
        clock.advance(Duration.ofSeconds(60));
        incidents.raise(dsl(), incidentOn(flowId, pairId), clock.instant());

        clock.advance(Duration.ofSeconds(1));
        IncidentClosing.Session session = closing.open(dsl(), flowId);
        session.closeWhatWentThrough(dsl());

        assertThat(incidents.open(dsl(), flowId)).hasSize(1);
    }

    /**
     * OPS-9.6: the pass that raised a cause again is evidence it is alive. Closed
     * by that same pass, the next delivery would open a new row — a failed fix
     * read as a new problem, and a decision the summary by cause could not tell
     * apart from one that worked.
     */
    @Test
    void aCauseThatFiredInThisJobIsNotClosedByIt() {
        UUID flowId = newFlow();
        UUID pairId = stuckPairWithAnIncident(flowId);

        IncidentClosing.Session session = closing.open(dsl(), flowId);
        clock.advance(Duration.ofSeconds(1));
        lifecycle.retry(dsl(), pairId);
        incidents.raise(dsl(), incidentOn(flowId, pairId), clock.instant());
        session.closeWhatWentThrough(dsl());

        assertThat(incidents.open(dsl(), flowId)).singleElement().satisfies(incident ->
                assertThat(incident.occurrences()).isEqualTo(2));
    }

    /** A flow-level incident belongs to no pair, so no pair's success closes it. */
    @Test
    void aFlowLevelIncidentIsNotClosedByAPairGoingThrough() {
        UUID flowId = newFlow();
        UUID pairId = stuckPairWithAnIncident(flowId);
        incidents.raise(dsl(), RaisedIncident.onFlow(flowId, IncidentDetail.of(
                IncidentClassifier.PERMISSION_DENIED, Map.of("statusCode", "403"))), clock.instant());

        IncidentClosing.Session session = closing.open(dsl(), flowId);
        clock.advance(Duration.ofSeconds(1));
        lifecycle.retry(dsl(), pairId);
        session.closeWhatWentThrough(dsl());

        assertThat(incidents.open(dsl(), flowId)).singleElement().satisfies(incident ->
                assertThat(incident.level()).isEqualTo(IncidentLevel.FLOW));
    }

    /**
     * The mirror of the flow-level rule, met from the other side: a cause the
     * pair's own state was never going to reflect.
     *
     * <p>The attachment job moves no pair state, by the third condition of
     * ORCH-3 — a refused attachment is an incident and never a transition — so
     * «this pair went through» is evidence about the field channel and about
     * nothing it reports. Closed on it, a permanently refused attachment is
     * un-blocked by somebody editing the record's description: the next
     * attachment tick no longer reads the pair as held, downloads the whole file
     * again and is refused again, on every edit of that record for ever. That is
     * the opposite of LINK-30.3's one incident per pair, and it is invisible —
     * every write succeeds and the incident looks properly closed.
     */
    @Test
    void aCauseThePairsStateSaysNothingAboutStaysOpen() {
        UUID flowId = newFlow();
        UUID pairId = stuckPairWithAnIncident(flowId);
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A, "OWN-1", null,
                IncidentDetail.of(IncidentClassifier.ATTACHMENT_TRANSFER_REFUSED,
                        Map.of("errorType", "ConnectorException"))), clock.instant());

        IncidentClosing.Session session = closing.open(dsl(), flowId);
        clock.advance(Duration.ofSeconds(1));
        lifecycle.retry(dsl(), pairId);
        session.closeWhatWentThrough(dsl());

        assertThat(incidents.open(dsl(), flowId))
                .as("the field cause this pass really did carry through is closed; the attachment"
                        + " cause is closed by the job that raised it, or by an operator's verdict,"
                        + " and by nothing else (LINK-33.1)")
                .singleElement()
                .satisfies(incident -> assertThat(incident.classifier())
                        .isEqualTo(IncidentClassifier.ATTACHMENT_TRANSFER_REFUSED));
    }

    /** Nothing open, nothing read, nothing written — the healthy case. */
    @Test
    void aFlowWithNoOpenIncidentsClosesNothing() {
        UUID flowId = newFlow();

        IncidentClosing.Session session = closing.open(dsl(), flowId);
        session.closeWhatWentThrough(dsl());

        assertThat(incidents.open(dsl(), flowId)).isEmpty();
    }

    private UUID stuckPairWithAnIncident(UUID flowId) {
        UUID pairId = newPair(flowId, "OWN-" + UUID.randomUUID());
        canonizedSynced(pairId);
        lifecycle.transition(dsl(), pairId, PairState.ERROR);
        incidents.raise(dsl(), incidentOn(flowId, pairId), clock.instant());
        // Raised by an earlier job: an incident last seen at or after the moment
        // a job began fired in that job, and is not closed by it (OPS-9.6).
        clock.advance(Duration.ofSeconds(1));
        return pairId;
    }

    private void canonizedSynced(UUID pairId) {
        canonize(pairId);
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
    }

    private static RaisedIncident incidentOn(UUID flowId, UUID pairId) {
        return RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A, "OWN-1", null,
                IncidentDetail.of(IncidentClassifier.FIELD_MISSING, Map.of("nativeField", "title")));
    }
}
