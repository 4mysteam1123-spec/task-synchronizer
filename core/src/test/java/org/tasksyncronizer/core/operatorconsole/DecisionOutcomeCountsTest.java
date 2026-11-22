package org.tasksyncronizer.core.operatorconsole;

import org.jooq.Record;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;

/**
 * The two numbers a cause row carries about an operator's decision (OPS-23,
 * D150): how many of its pairs still wait to be re-read, and how many fired
 * again after the last applied {@code RETRY_CAUSE}.
 *
 * <p>Counted by the database in {@code v_incidents_by_cause}, over the same
 * «decided» predicate the holds read (OPS-10) — a second query of
 * {@code resolution} would be a second answer to one question.
 */
class DecisionOutcomeCountsTest extends AbstractOperatorConsolePostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-26T12:00:00Z");

    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final ResolutionRepository resolutions = new ResolutionRepository();

    @Test
    @DisplayName("OPS-23.10: a decision being carried out — the rest wait, none fired again")
    void aDecisionBeingCarriedOut() {
        UUID flowId = newFlow();
        List<UUID> pairs = unmapped(flowId, 33, NOON);
        retry(flowId, pairs.get(0), NOON.plusSeconds(60));
        pairs.forEach(pair -> owe(pair, NOON.plusSeconds(60)));
        // The first tick re-read twenty and the value resolved: their incidents
        // closed and their debts were settled.
        for (UUID reread : pairs.subList(0, 20)) {
            settle(reread);
            incidents.closeFor(dsl(), flowId, List.of(reread), NOON.plusSeconds(121), NOON.plusSeconds(120));
        }

        Record row = causeRow(flowId);

        assertThat(row.get("pairs", Long.class)).isEqualTo(13L);
        assertThat(row.get("pairs_reread_owed", Long.class)).isEqualTo(13L);
        assertThat(row.get("pairs_refired_after_decision", Long.class)).isEqualTo(0L);
    }

    @Test
    @DisplayName("OPS-23.11: a decision carried out while the cause is alive — none wait, five fired again")
    void aDecisionCarriedOutOverALiveCause() {
        UUID flowId = newFlow();
        List<UUID> pairs = unmapped(flowId, 5, NOON);
        retry(flowId, pairs.get(0), NOON.plusSeconds(60));
        for (UUID pair : pairs) {
            // Re-read, and the same value is still not mapped.
            raiseUnmapped(flowId, pair, NOON.plusSeconds(120));
        }

        Record row = causeRow(flowId);

        assertThat(row.get("pairs", Long.class)).isEqualTo(5L);
        assertThat(row.get("pairs_reread_owed", Long.class)).isEqualTo(0L);
        assertThat(row.get("pairs_refired_after_decision", Long.class)).isEqualTo(5L);
    }

    @Test
    @DisplayName("OPS-23.12: no decision was applied — the count is distinguishable from zero")
    void noDecisionWasApplied() {
        UUID flowId = newFlow();
        unmapped(flowId, 3, NOON);

        Record row = causeRow(flowId);

        assertThat(row.get("pairs_refired_after_decision"))
                .as("«no decision» and «a decision, and nothing fired again» send an operator in"
                        + " opposite directions")
                .isNull();
        assertThat(row.get("pairs_reread_owed", Long.class)).isEqualTo(0L);
    }

    @Test
    @DisplayName("OPS-23: a debt on the other side of the pair is not a debt of this cause")
    void aDebtIsCountedOnTheSideTheIncidentNames() {
        UUID flowId = newFlow();
        UUID pair = unmapped(flowId, 1, NOON).get(0);
        dsl().update(ENTITY_PAIR).set(ENTITY_PAIR.REREAD_OWED_A, NOON.atOffset(ZoneOffset.UTC))
                .where(ENTITY_PAIR.ID.eq(pair)).execute();

        assertThat(causeRow(flowId).get("pairs_reread_owed", Long.class)).isEqualTo(0L);
    }

    private Record causeRow(UUID flowId) {
        return dsl().fetchSingle("select * from v_incidents_by_cause where flow_id = ?", flowId);
    }

    private List<UUID> unmapped(UUID flowId, int count, Instant at) {
        List<UUID> pairs = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            UUID pair = newPair(flowId, "EXT-" + i);
            raiseUnmapped(flowId, pair, at);
            pairs.add(pair);
        }
        return pairs;
    }

    private void raiseUnmapped(UUID flowId, UUID pairId, Instant at) {
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.B, null, null,
                IncidentDetail.of(IncidentClassifier.VALUE_NOT_MAPPED, Map.of(
                        "value", "Blocked", "canonField", "status"))), at);
    }

    private static void owe(UUID pairId, Instant at) {
        dsl().update(ENTITY_PAIR).set(ENTITY_PAIR.REREAD_OWED_B, at.atOffset(ZoneOffset.UTC))
                .where(ENTITY_PAIR.ID.eq(pairId)).execute();
    }

    private static void settle(UUID pairId) {
        dsl().execute("update entity_pair set reread_owed_b = null where id = ?", pairId);
    }

    private void retry(UUID flowId, UUID pairId, Instant appliedAt) {
        SyncIncident incident = incidents.openForPair(dsl(), pairId).get(0);
        UUID decision = resolutions.accept(dsl(),
                Resolution.retryCause(incident.id(), flowId, "operator"), appliedAt.minusSeconds(30));
        resolutions.markApplied(dsl(), decision, appliedAt);
    }
}
