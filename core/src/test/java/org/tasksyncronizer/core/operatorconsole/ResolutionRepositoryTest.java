package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 3.1–3.2: the operator's decision as a row, and nothing else (D57, D71,
 * OPS-8).
 *
 * <p>The insertion records an <em>intention</em>. It does not move the pair,
 * because moving a pair is a write to {@code entity_pair} and that has to go
 * under the flow's advisory lock (D34) — which the insertion, arriving over
 * HTTP, must not take. So the row waits for a tick, and what the operator is
 * shown is "accepted, will be applied", never "done".
 */
class ResolutionRepositoryTest extends AbstractOperatorConsolePostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-05T12:00:00Z");
    private static final String OPERATOR = "operator";

    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final ResolutionRepository resolutions = new ResolutionRepository();

    @Test
    void anAcceptedDecisionWaitsToBeApplied() {
        UUID flowId = newFlow();
        UUID incidentId = openIncident(flowId);

        UUID id = resolutions.accept(dsl(),
                Resolution.retryCause(incidentId, flowId, OPERATOR), NOON);

        assertThat(resolutions.pending(dsl(), flowId, 100)).singleElement().satisfies(pending -> {
            assertThat(pending.id()).isEqualTo(id);
            assertThat(pending.action()).isEqualTo(ResolutionAction.RETRY_CAUSE);
            assertThat(pending.actor()).isEqualTo(OPERATOR);
            assertThat(pending.acceptedAt()).isEqualTo(NOON);
            assertThat(pending.appliedAt()).isNull();
        });
    }

    /**
     * The insertion does not close the incident. Closing follows a pair that
     * actually went through (OPS-9): closed on insertion, a fix that did not
     * work reopens as a second incident under a new id, which an operator reads
     * as a new problem rather than as their own fix not having taken.
     */
    @Test
    void acceptingADecisionLeavesTheIncidentOpen() {
        UUID flowId = newFlow();
        UUID incidentId = openIncident(flowId);

        resolutions.accept(dsl(), Resolution.retryCause(incidentId, flowId, OPERATOR), NOON);

        assertThat(incidents.find(dsl(), incidentId)).hasValueSatisfying(
                incident -> assertThat(incident.open()).isTrue());
    }

    @Test
    void anAppliedDecisionIsNoLongerPending() {
        UUID flowId = newFlow();
        UUID id = resolutions.accept(dsl(),
                Resolution.retryCause(openIncident(flowId), flowId, OPERATOR), NOON);

        resolutions.markApplied(dsl(), id, NOON.plusSeconds(60));

        assertThat(resolutions.pending(dsl(), flowId, 100)).isEmpty();
        assertThat(resolutions.forIncident(dsl(), openIncidentOf(flowId)))
                .as("append-only: applying records when, and removes nothing")
                .hasSize(1);
    }

    /**
     * D115's form: one intermediate revision the target system cannot express,
     * marked skipped so the replay goes on from the next one rather than from
     * the start of the batch (OPS-8.3).
     */
    @Test
    void theRevisionSkipCarriesTheRevisionItSkips() {
        UUID flowId = newFlow();
        UUID incidentId = openIncident(flowId);

        resolutions.accept(dsl(),
                Resolution.skipRevision(incidentId, flowId, OPERATOR, "r3"), NOON);

        assertThat(resolutions.pending(dsl(), flowId, 100)).singleElement().satisfies(pending -> {
            assertThat(pending.action()).isEqualTo(ResolutionAction.SKIP_REVISION);
            assertThat(pending.detail()).containsEntry("revision", "r3");
        });
    }

    /** A form that names no revision is not a revision skip, and is refused as one. */
    @Test
    void aRevisionSkipWithoutARevisionIsRefused() {
        assertThatThrownBy(() -> Resolution.skipRevision(UUID.randomUUID(), UUID.randomUUID(), OPERATOR, " "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("revision");
    }

    /**
     * Two decisions about one incident both stand. The operator retried, it did
     * not work, and they retried again after fixing something else: an
     * append-only log answers "what was tried and when", which one mutable row
     * per incident could not.
     */
    @Test
    void aSecondDecisionOnTheSameIncidentIsASecondRow() {
        UUID flowId = newFlow();
        UUID incidentId = openIncident(flowId);

        UUID first = resolutions.accept(dsl(),
                Resolution.retryCause(incidentId, flowId, OPERATOR), NOON);
        resolutions.markApplied(dsl(), first, NOON.plusSeconds(60));
        resolutions.accept(dsl(),
                Resolution.retryCause(incidentId, flowId, OPERATOR), NOON.plusSeconds(600));

        assertThat(resolutions.forIncident(dsl(), incidentId)).hasSize(2);
        assertThat(resolutions.pending(dsl(), flowId, 100))
                .as("only the one that has not been applied is offered to a tick")
                .hasSize(1);
    }

    @Test
    @DisplayName("DEC-2, OPS-8: a side taken names the pair, the field, the side and what was shown")
    void aSideTakenNamesThePairTheFieldAndWhatWasShown() {
        UUID flowId = newFlow();
        UUID incidentId = openIncident(flowId);
        UUID pairId = incidents.find(dsl(), incidentId).orElseThrow().pairId();

        UUID id = resolutions.accept(dsl(), Resolution.takeSide(incidentId, pairId, flowId, OPERATOR,
                "title", SideLabel.A, new Resolution.ShownField("s0", "a1", null),
                "both teams agreed on A's wording"), NOON);

        assertThat(resolutions.pending(dsl(), flowId, 100)).singleElement().satisfies(pending -> {
            assertThat(pending.id()).isEqualTo(id);
            assertThat(pending.action()).isEqualTo(ResolutionAction.TAKE_SIDE);
            assertThat(pending.incidentId()).isEqualTo(incidentId);
            assertThat(pending.pairId()).isEqualTo(pairId);
            assertThat(pending.canonField()).isEqualTo("title");
            assertThat(pending.side()).isEqualTo(SideLabel.A);
            assertThat(pending.shownField()).isEqualTo(new Resolution.ShownField("s0", "a1", null));
            assertThat(pending.reason()).isEqualTo("both teams agreed on A's wording");
            assertThat(pending.outcome()).isNull();
        });
    }

    @Test
    @DisplayName("DEC-8: the two destructive forms are refused without a reason a person wrote")
    void theDestructiveFormsNeedAReason() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> Resolution.takeSide(id, id, id, OPERATOR, "title", SideLabel.A,
                new Resolution.ShownField(null, "a", "b"), " "))
                .isInstanceOf(IncompleteResolutionException.class)
                .hasMessageContaining("reason");
        assertThatThrownBy(() -> Resolution.carryDeletion(id, id, id, OPERATOR, SideLabel.B, "h", null))
                .isInstanceOf(IncompleteResolutionException.class)
                .hasMessageContaining("reason");
    }

    @Test
    @DisplayName("DEC-5, OPS-8: a re-read names the pair and no incident")
    void aRereadNamesThePairAndNoIncident() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-" + UUID.randomUUID());

        resolutions.accept(dsl(), Resolution.rereadPair(pairId, flowId, OPERATOR), NOON);

        assertThat(resolutions.pending(dsl(), flowId, 100)).singleElement().satisfies(pending -> {
            assertThat(pending.action()).isEqualTo(ResolutionAction.REREAD_PAIR);
            assertThat(pending.pairId()).isEqualTo(pairId);
            assertThat(pending.incidentId()).isNull();
        });
        assertThat(resolutions.forPair(dsl(), pairId)).hasSize(1);
    }

    @Test
    @DisplayName("OPS-8.5: the schema refuses a subject that does not follow the form")
    void theSchemaHoldsTheSubjectToTheForm() {
        UUID flowId = newFlow();
        UUID incidentId = openIncident(flowId);
        UUID pairId = incidents.find(dsl(), incidentId).orElseThrow().pairId();

        assertThatThrownBy(() -> insert(flowId, "REREAD_PAIR", incidentId, pairId))
                .as("a re-read is about the pair, and a bystanding incident would be retried on the way")
                .hasMessageContaining("resolution_names_its_subject");
        assertThatThrownBy(() -> insert(flowId, "REREAD_PAIR", null, null))
                .hasMessageContaining("resolution_names_its_subject");
        assertThatThrownBy(() -> insert(flowId, "TAKE_SIDE", incidentId, null))
                .as("a destructive decision names the one pair it destroys an edit of (DEC-1)")
                .hasMessageContaining("resolution_names_its_subject");
        assertThatThrownBy(() -> insert(flowId, "REWIND_WATERMARK", null, pairId))
                .hasMessageContaining("resolution_names_its_subject");
        insert(flowId, "REREAD_PAIR", null, pairId);
        insert(flowId, "RETRY_CAUSE", incidentId, null);
    }

    @Test
    @DisplayName("OPS-8, DEC-7: a form with nothing to go stale is APPLIED when the tick takes it")
    void aRetryIsAppliedWhenTaken() {
        UUID flowId = newFlow();
        UUID id = resolutions.accept(dsl(),
                Resolution.retryCause(openIncident(flowId), flowId, OPERATOR), NOON);

        resolutions.markApplied(dsl(), id, NOON.plusSeconds(60));

        assertThat(resolutions.find(dsl(), id).orElseThrow().outcome()).isEqualTo(DecisionOutcome.APPLIED);
    }

    @Test
    @DisplayName("DEC-7: a side taken is taken by the tick and settled by its executor, with a reason")
    void aSideTakenIsSettledByItsExecutor() {
        UUID flowId = newFlow();
        UUID incidentId = openIncident(flowId);
        UUID pairId = incidents.find(dsl(), incidentId).orElseThrow().pairId();
        UUID id = resolutions.accept(dsl(), Resolution.takeSide(incidentId, pairId, flowId, OPERATOR,
                "title", SideLabel.A, new Resolution.ShownField("s0", "a1", "b1"), "agreed"), NOON);

        resolutions.markApplied(dsl(), id, NOON.plusSeconds(60));
        assertThat(resolutions.find(dsl(), id).orElseThrow()).satisfies(taken -> {
            assertThat(taken.appliedAt()).isNotNull();
            assertThat(taken.outcome()).as("taken off the queue is not the same as carried out").isNull();
        });
        assertThat(resolutions.openOnPair(dsl(), pairId)).extracting(Resolution::id).containsExactly(id);

        resolutions.settle(dsl(), id, DecisionOutcome.STALE, "ShownStateChanged", NOON.plusSeconds(120));

        assertThat(resolutions.find(dsl(), id).orElseThrow()).satisfies(settled -> {
            assertThat(settled.outcome()).isEqualTo(DecisionOutcome.STALE);
            assertThat(settled.outcomeReason()).isEqualTo("ShownStateChanged");
        });
        assertThat(resolutions.openOnPair(dsl(), pairId)).isEmpty();
    }

    @Test
    @DisplayName("DEC-7, OPS-8.6: the last decision on each open incident of a flow, in one read")
    void theLastDecisionOnEachOpenIncident() {
        UUID flowId = newFlow();
        UUID first = openIncident(flowId);
        UUID second = openIncident(flowId);
        UUID older = resolutions.accept(dsl(), Resolution.retryCause(first, flowId, OPERATOR), NOON);
        UUID newer = resolutions.accept(dsl(), Resolution.retryCause(first, flowId, OPERATOR),
                NOON.plusSeconds(60));
        resolutions.markApplied(dsl(), older, NOON.plusSeconds(30));
        UUID closedOnes = resolutions.accept(dsl(), Resolution.retryCause(second, flowId, OPERATOR), NOON);
        incidents.closeById(dsl(), second, NOON.plusSeconds(90));

        assertThat(resolutions.lastOnOpenIncidents(dsl(), flowId))
                .as("one row per open incident, the newest; a closed incident's decision is history")
                .extracting(Resolution::id)
                .containsExactly(newer)
                .doesNotContain(older, closedOnes);
    }

    private void insert(UUID flowId, String action, UUID incidentId, UUID pairId) {
        dsl().execute("insert into resolution (id, incident_id, pair_id, flow_id, action, detail, actor,"
                        + " created_at) values (?, ?, ?, ?, ?, '{}'::jsonb, 'x', now())",
                UUID.randomUUID(), incidentId, pairId, flowId, action);
    }

    private UUID openIncident(UUID flowId) {
        UUID pairId = newPair(flowId, "OWN-" + UUID.randomUUID());
        incidents.raise(dsl(), RaisedIncident.onPair(
                flowId, TASK, pairId, SideLabel.A, "OWN-1", null,
                IncidentDetail.of(IncidentClassifier.FIELD_MISSING, Map.of("nativeField", "title"))),
                NOON);
        return openIncidentOf(flowId);
    }

    private UUID openIncidentOf(UUID flowId) {
        List<SyncIncident> open = incidents.open(dsl(), flowId);
        return open.get(open.size() - 1).id();
    }
}
