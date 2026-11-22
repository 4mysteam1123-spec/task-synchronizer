package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.Record;
import org.jooq.Result;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.InMemoryDeferredOperations;
import org.tasksyncronizer.core.pair.MutableClock;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 7.6: one test per view, each asking the view alone the question the view
 * is named after (OPS-13).
 *
 * <p>They matter beyond the screens. OPS-1 requires that triage stay possible
 * with the HTTP surface switched off, and then these views <em>are</em> the
 * tool — which is also why the runbook's queries have to be checked against the
 * real schema rather than written as illustrative pseudo-SQL (OPS-16).
 */
class OperatorViewsTest extends AbstractOperatorConsolePostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOON = Instant.parse("2026-09-05T12:00:00Z");

    private final MutableClock clock = new MutableClock(NOON);
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final PairLifecycle lifecycle =
            new PairLifecycle(clock, new InMemoryDeferredOperations());

    @Test
    void openIncidentsAreReadableWithoutAJoinAndSayWhetherThePairIsStillStuck() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-1");
        canonize(pairId);
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
        lifecycle.transition(dsl(), pairId, PairState.ERROR);
        raise(flowId, pairId, "titel");

        Result<Record> rows = dsl().fetch(
                "select * from v_incidents_open where flow_id = ?", flowId);

        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.get("classifier")).isEqualTo("FIELD_MISSING");
            assertThat(row.get("level")).isEqualTo("PAIR");
            assertThat(row.get("pair_state")).isEqualTo("ERROR");
            assertThat(row.get("external_id_a")).isEqualTo("OWN-1");
            assertThat(row.get("decisions_taken", Long.class)).isZero();
        });
    }

    /** A closed incident is history, and history is not what is open. */
    @Test
    void aClosedIncidentIsNotInTheOpenView() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-1");
        raise(flowId, pairId, "titel");
        incidents.closeFor(dsl(), flowId, List.of(pairId), NOON.plusSeconds(1), NOON);

        assertThat(dsl().fetch("select * from v_incidents_open where flow_id = ?", flowId)).isEmpty();
    }

    /**
     * OPS-13.1: "is one cause spiking?" — grouped by classifier <em>and</em>
     * cause, because a hundred {@code FIELD_MISSING} is either one typo across a
     * hundred records or a hundred different fields, and those are two entirely
     * different investigations.
     */
    @Test
    void causesAreCountedApartAndCarryBothPairsAndFirings() {
        UUID flowId = newFlow();
        UUID first = newPair(flowId, "OWN-1");
        UUID second = newPair(flowId, "OWN-2");
        raise(flowId, first, "titel");
        raise(flowId, first, "titel");
        raise(flowId, second, "titel");
        raise(flowId, second, "asignee");

        Result<Record> rows = dsl().fetch(
                "select * from v_incidents_by_cause where flow_id = ? order by pairs desc", flowId);

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("pairs", Long.class))
                .as("what the threshold counts: distinct pairs against one cause")
                .isEqualTo(2L);
        assertThat(rows.get(0).get("occurrences", Long.class))
                .as("and the scale of firings, which answers whether a fix took")
                .isEqualTo(3L);
        assertThat(rows.get(1).get("pairs", Long.class)).isEqualTo(1L);
    }

    @Test
    void flowHealthAnswersWhatIsStuckWhereTheLoadIsAndWhetherAThresholdExists() {
        UUID flowId = newFlow();
        new FlowConfigRepository().save(dsl(), flowId, document(), 0);
        UUID pairId = newPair(flowId, "OWN-1");
        canonize(pairId);
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
        raise(flowId, pairId, "titel");

        Record row = dsl().fetchSingle("select * from v_flow_health where flow_id = ?", flowId);

        assertThat(row.get("pairs_synced", Long.class)).isEqualTo(1L);
        assertThat(row.get("incidents_open", Long.class)).isEqualTo(1L);
        assertThat(row.get("causes_open", Long.class)).isEqualTo(1L);
        assertThat(row.get("worst_cause_pairs", Long.class)).isEqualTo(1L);
        assertThat(row.get("threshold_pairs_per_cause", Integer.class))
                .as("a declared threshold is visible; its absence is a null, not a silence")
                .isEqualTo(2);
        assertThat(row.field("master_resolutions"))
                .as("the master-resolution column ships with conflict-console; an empty one here"
                        + " would read as 'no conflicts' and a dashboard built on it would lie")
                .isNull();
    }

    /**
     * OPS-20.4: the row has to be nameable. A flow with no name shows a label
     * derived from its document (UI-22), and the dashboard reads a row per flow
     * on a timer — so the constituents of that label travel with the row rather
     * than costing a whole document read (57–207 KB) per unnamed flow per
     * repaint.
     *
     * <p>The <em>constituents</em>, never the glued label: gluing here would be
     * a second computation of what the shell already computes over an open
     * document (D135), and the first edit to either would diverge in silence.
     */
    @Test
    void flowHealthCarriesTheNameAndTheConstituentsOfADerivedLabel() {
        UUID named = newFlow();
        new FlowConfigRepository().save(dsl(), named, document(), 0);
        dsl().execute("update flow set name = ? where id = ?", "Продукты", named);
        UUID unnamed = newFlow();
        new FlowConfigRepository().save(dsl(), unnamed, document(), 0);

        Record namedRow = dsl().fetchSingle("select * from v_flow_health where flow_id = ?", named);
        Record unnamedRow = dsl().fetchSingle("select * from v_flow_health where flow_id = ?", unnamed);

        assertThat(namedRow.get("name")).isEqualTo("Продукты");
        assertThat(unnamedRow.get("name"))
                .as("no name is a null, which is the state UI-22 lets the shell derive a label in")
                .isNull();
        assertThat(unnamedRow.get("side_connectors", String.class))
                .as("both sides' connectors, by side label, as the shell reads them off a document")
                .isEqualTo("[\"own-system\", \"jira\"]");
        assertThat(unnamedRow.get("selection_keys", String.class)).isEqualTo("[\"task\"]");
        assertThat(namedRow.get("side_connectors", String.class))
                .as("carried for a named flow too: a name can be cleared, and the row is one shape")
                .isEqualTo("[\"own-system\", \"jira\"]");
    }

    /** A flow that declares no threshold shows that, rather than showing nothing. */
    @Test
    void aFlowWithNoThresholdSectionSaysSoRatherThanStayingSilent() {
        UUID flowId = newFlow();
        new FlowConfigRepository().save(dsl(), flowId, documentWithoutThreshold(), 0);

        Record row = dsl().fetchSingle("select * from v_flow_health where flow_id = ?", flowId);

        assertThat(row.get("threshold_pairs_per_cause", Integer.class)).isNull();
    }

    /**
     * OPS-13.2: the deferred operation and the pair standing on it are two sides
     * of one wait, sharing one TTL (D30). Served separately they read as two
     * problems.
     */
    @Test
    void aStuckWaitIsOneRowCarryingBothSidesOfIt() {
        UUID flowId = newFlow();
        new FlowConfigRepository().save(dsl(), flowId, document(), 0);
        UUID pairId = newPair(flowId, "OWN-1");
        dsl().execute("""
                insert into pending_operation (id, flow_id, pair_id, dependency, recorded_at)
                values (?, ?, ?, 'parent:EXT-9', now())""",
                UUID.randomUUID(), flowId, pairId);
        // And a wait the applying half withdrew — the third outcome (LINK-26,
        // V29). Withdrawal does not move the pair, so such a row would stay in
        // this view for ever: on a pair still deferred by one wait an operator
        // would read N stuck ones, and not one of them would ever shift.
        dsl().execute("""
                insert into pending_operation
                    (id, flow_id, pair_id, dependency, recorded_at, withdrawn_at)
                values (?, ?, ?, 'parent:EXT-7', now(), now())""",
                UUID.randomUUID(), flowId, pairId);
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
        dsl().execute("update entity_pair set state = 'DEFERRED', deferred_from = 'SYNCED'"
                + " where id = ?", pairId);

        Result<Record> rows = dsl().fetch(
                "select * from v_deferred_stuck where flow_id = ?", flowId);

        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.get("pair_id")).isEqualTo(pairId);
            assertThat(row.get("dependency")).isEqualTo("parent:EXT-9");
            assertThat(row.get("deferred_from")).isEqualTo("SYNCED");
            assertThat(row.get("declared_ttl"))
                    .as("the TTL the flow declares, beside the wait it applies to — one row, not two")
                    .isEqualTo("PT24H");
        });
    }

    private void raise(UUID flowId, UUID pairId, String field) {
        incidents.raise(dsl(), RaisedIncident.onPair(
                flowId, TASK, pairId, SideLabel.A, "OWN-1", null,
                IncidentDetail.of(IncidentClassifier.FIELD_MISSING, Map.of("nativeField", field))),
                clock.instant());
    }

    private static com.fasterxml.jackson.databind.JsonNode document() {
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}},
                 "incidentThreshold": {"pairsPerCause": 2},
                 "deferredWork": {"ttl": "PT24H"}}""");
    }

    private static com.fasterxml.jackson.databind.JsonNode documentWithoutThreshold() {
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}}}""");
    }

    private static com.fasterxml.jackson.databind.JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
