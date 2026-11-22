package org.tasksyncronizer.core.conflictresolution;

import com.fasterxml.jackson.databind.node.TextNode;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.changeapplication.DiscardedValue;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Task 6.3 (OPS-16, CR-14): the queries this capability puts in the runbook run
 * against the schema this jar ships, and answer what CR-14 says they answer.
 *
 * <p><b>Why this exists beside {@code RunbookQueriesAreCheckedTest}.</b> That
 * one is bounded by two headings of the triage section on purpose — an
 * unbounded scan would be a scan whose contents nobody chose. These queries live
 * where the master declaration is described, because that is where an operator
 * reading about master is standing, and they are the way in without a surface
 * (D59) beside the {@code v_flow_health} columns that carry the same numbers.
 * Unchecked SQL in a runbook is discovered by the one person who cannot afford
 * to discover it.
 *
 * <p><b>And they are executed rather than only planned.</b> The repository ships
 * a writer and no count, so the only other statement these are compared against
 * is the view's ({@code FlowHealthMasterColumnsTest}) — one statement of
 * "confirmed rows only" and of
 * "a carried deletion is one event, not one row per field", laid on the artifact
 * an operator runs. Planning alone would have caught a renamed column and
 * nothing about what the numbers mean.
 */
class RunbookCountQueriesRunTest extends AbstractFlowConfigPostgresTest {

    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-23T12:00:00Z");
    private static final String UUID_LITERAL = "'00000000-0000-0000-0000-000000000000'::uuid";

    private final DiscardedValueRepository journal =
            new DiscardedValueRepository(Clock.fixed(NOON, ZoneOffset.UTC));
    private final EntityPairRepository pairs = new EntityPairRepository();

    @Test
    @DisplayName("CR-14: the runbook's queries about master are real SQL, not illustrations")
    void everyQueryOfTheMasterSectionRuns() {
        List<String> statements = RunbookCounts.queriesOfTheMasterSection();

        assertThat(statements)
                .as("the section is where these live; a shorter list means one moved or was"
                        + " deleted, and a test quietly stopped checking anything")
                .hasSize(3);
        statements.forEach(sql -> assertThatCode(() -> dsl().execute("explain " + bound(sql)))
                .as("runbook query:%n%s", sql)
                .doesNotThrowAnyException());
    }

    @Test
    @DisplayName("CR-8.2: the runbook's count leaves an unconfirmed row out")
    void anUnconfirmedRowIsNotCounted() {
        UUID flowId = newFlow();
        UUID pairId = pair(flowId, "EXT-1").id();
        DiscardedValue confirmed = resolution(flowId, pairId, "title", NOON);
        journal.record(dsl(), confirmed);
        journal.record(dsl(), resolution(flowId, pairId, "status", NOON.plusSeconds(1)));
        journal.confirm(dsl(), List.of(confirmed));

        assertThat(RunbookCounts.resolutionsByField(dsl(), flowId))
                .as("the count is of what was carried out; a row whose write never confirmed is"
                        + " a decision that was taken rather than one that landed")
                .containsExactlyEntriesOf(java.util.Map.of("title", 1L));
    }

    @Test
    @DisplayName("CR-14: a carried deletion is one event, however wide the record it destroyed")
    void aCarriedDeletionCountsOnceAndNotOncePerField() {
        UUID flowId = newFlow();
        UUID pairId = pair(flowId, "EXT-1").id();
        List<DiscardedValue> destroyed = List.of(
                DiscardedValue.discardedByMasterDeletion(
                        flowId, TASK, pairId, "title", TextNode.valueOf("an issue"), NOON),
                DiscardedValue.discardedByMasterDeletion(
                        flowId, TASK, pairId, "status", TextNode.valueOf("open"), NOON),
                DiscardedValue.discardedByMasterDeletion(
                        flowId, TASK, pairId, "assignee", TextNode.valueOf("nobody"), NOON));
        destroyed.forEach(row -> journal.record(dsl(), row));
        journal.confirm(dsl(), destroyed);

        assertThat(RunbookCounts.deletionsCarried(dsl(), flowId))
                .as("the rows of one destruction share their moment, so the event is"
                        + " (pair_id, at) — counted per row, a record of twenty fields would"
                        + " read as twenty times master's word outweighing an edit")
                .isEqualTo(1);
        assertThat(RunbookCounts.resolutionsByField(dsl(), flowId))
                .as("and the by-field count does not take them in either: it answers about"
                        + " values master overwrote and batches that stopped, whose unit is the"
                        + " row")
                .isEmpty();
    }

    @Test
    @DisplayName("CR-14: a resolution and a stopped batch are counted by the same number")
    void aResolutionAndAStoppedBatchShareTheCount() {
        UUID flowId = newFlow();
        UUID resolved = pair(flowId, "EXT-1").id();
        UUID stopped = pair(flowId, "EXT-2").id();
        DiscardedValue row = resolution(flowId, resolved, "title", NOON);
        journal.record(dsl(), row);
        journal.confirm(dsl(), List.of(row));
        journal.record(dsl(), DiscardedValue.replayStopped(flowId, TASK, stopped, "title", NOON));

        assertThat(RunbookCounts.resolutionsByField(dsl(), flowId))
                .as("one aggregate over one table rather than two numbers beside each other"
                        + " (D113, CR-14)")
                .containsExactlyEntriesOf(java.util.Map.of("title", 2L));
        assertThat(RunbookCounts.deletionsCarried(dsl(), flowId)).isZero();
    }

    private static DiscardedValue resolution(UUID flowId, UUID pairId, String field, Instant at) {
        return DiscardedValue.resolvedByMaster(
                flowId, TASK, pairId, field, TextNode.valueOf("what the other side held"), at);
    }

    /** The placeholders the runbook writes, as values Postgres can plan. */
    private static String bound(String sql) {
        return sql.replace("'<flow id>'", UUID_LITERAL).replace("'<pair id>'", UUID_LITERAL);
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    private static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }

    private EntityPair pair(UUID flowId, String externalId) {
        EntityPair pending = pairs.createPending(
                dsl(), new EntityPairIdentity(flowId, TASK, null, externalId), NOON);
        return pairs.updateState(dsl(), pending.id(), PairState.PENDING, PairState.SYNCED,
                null, null, NOON).orElseThrow();
    }
}
