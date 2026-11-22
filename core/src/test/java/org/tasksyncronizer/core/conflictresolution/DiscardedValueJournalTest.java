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

/**
 * Tasks 2.1–2.5: the one copy of the work a master resolution destroys (D52,
 * CR-8), and the two properties that make it worth having.
 *
 * <p><b>Written before the external write and confirmed after.</b> Of the two
 * orderings exactly one survives a crash, and the platform has made this choice
 * before — "the pair is written before its counterpart is created, never
 * after". In the other order a node that stops between the write and the commit
 * leaves the receiving side carrying master's value, both sides agreeing, the
 * comparison converged and the snapshot catching up: the row would never appear
 * at all, and the only account of the erased edit would be gone.
 *
 * <p><b>No foreign key on {@code entity_pair}.</b> {@code sync_incident} has
 * one, declared {@code on delete cascade}, and the same shape here would
 * destroy the journal in exactly the case it exists for: a deletion carried
 * from master makes the pair a tombstone, the retention sweep removes the row,
 * and the only copy of the overwritten work leaves with it on the thirtieth
 * day.
 */
class DiscardedValueJournalTest extends AbstractFlowConfigPostgresTest {

    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-23T12:00:00Z");

    /** Deliberately not {@link #NOON}: the two columns answer different questions. */
    private static final Instant CONFIRMED_AT = Instant.parse("2026-09-23T12:00:07Z");

    private final DiscardedValueRepository journal =
            new DiscardedValueRepository(Clock.fixed(CONFIRMED_AT, ZoneOffset.UTC));
    private final EntityPairRepository pairs = new EntityPairRepository();

    @Test
    @DisplayName("CR-8.1: what master overwrote is recoverable, by flow, selection, pair and field")
    void whatWasOverwrittenIsRecoverable() {
        UUID flowId = newFlow();
        UUID pairId = pair(flowId, "EXT-1").id();
        DiscardedValue row = DiscardedValue.resolvedByMaster(
                flowId, TASK, pairId, "title", TextNode.valueOf("edited by a person"), NOON);

        journal.record(dsl(), row);

        assertThat(DiscardedValueRows.of(dsl(), pairId)).singleElement().satisfies(stored -> {
            assertThat(stored.canonField()).isEqualTo("title");
            assertThat(stored.value())
                    .as("canonical, and never the external system's native value: canon is the"
                            + " engine's contract, and a native copy would be the first business"
                            + " data of an external system this core keeps on disk (D6, D91)")
                    .isEqualTo(TextNode.valueOf("edited by a person"));
        });
    }

    @Test
    @DisplayName("CR-8.2: a crash between the row and the write leaves it unconfirmed, and uncounted")
    void anUnconfirmedRowIsEvidenceOfADecisionAndNotOfAWrite() {
        UUID flowId = newFlow();
        UUID pairId = pair(flowId, "EXT-1").id();
        journal.record(dsl(), DiscardedValue.resolvedByMaster(
                flowId, TASK, pairId, "title", TextNode.valueOf("edited here"), NOON));

        assertThat(DiscardedValueRows.of(dsl(), pairId)).singleElement()
                .satisfies(stored -> assertThat(stored.confirmed()).isFalse());
        assertThat(RunbookCounts.resolutionsByField(dsl(), flowId))
                .as("the count is of what was carried out, and a row whose write never"
                        + " confirmed is a decision that was taken rather than one that landed")
                .isEmpty();
    }

    @Test
    @DisplayName("CR-14.1: a confirmed resolution grows the count of this flow and field by one")
    void aConfirmedResolutionIsCounted() {
        UUID flowId = newFlow();
        UUID first = pair(flowId, "EXT-1").id();
        UUID second = pair(flowId, "EXT-2").id();
        DiscardedValue one = DiscardedValue.resolvedByMaster(
                flowId, TASK, first, "title", TextNode.valueOf("here"), NOON);
        DiscardedValue two = DiscardedValue.resolvedByMaster(
                flowId, TASK, second, "title", TextNode.valueOf("also here"), NOON);
        DiscardedValue other = DiscardedValue.resolvedByMaster(
                flowId, TASK, second, "status", TextNode.valueOf("open"), NOON);

        journal.record(dsl(), one);
        journal.record(dsl(), two);
        journal.record(dsl(), other);
        journal.confirm(dsl(), List.of(one, two, other));

        assertThat(RunbookCounts.resolutionsByField(dsl(), flowId))
                .as("by flow and by field, which is the question D73 asks — and it is an"
                        + " aggregate over the journal rather than a second number beside it")
                .containsEntry("title", 2L)
                .containsEntry("status", 1L);
    }

    @Test
    @DisplayName("CR-8.2: the confirmation is stamped when it happened, not when it was decided")
    void theConfirmationCarriesItsOwnMoment() {
        UUID flowId = newFlow();
        UUID pairId = pair(flowId, "EXT-1").id();
        DiscardedValue row = DiscardedValue.resolvedByMaster(
                flowId, TASK, pairId, "title", TextNode.valueOf("erased"), NOON);
        journal.record(dsl(), row);

        journal.confirm(dsl(), List.of(row));

        assertThat(DiscardedValueRows.confirmedAt(dsl(), pairId, "title"))
                .as("V35 words the column as the moment the write into the external system was"
                        + " confirmed, and the row's own `at` is the moment the decision was"
                        + " taken. Stamped with `at`, the two would be equal on every confirmed"
                        + " row and the interval between deciding and confirming — which is what"
                        + " a slow or a replayed write shows up as — would always read zero")
                .contains(CONFIRMED_AT);
    }

    @Test
    @DisplayName("CR-8.3: the rows outlive the pair they were about")
    void theRowsSurviveTheTombstoneOfTheirPair() {
        UUID flowId = newFlow();
        UUID pairId = pair(flowId, "EXT-1").id();
        DiscardedValue row = DiscardedValue.resolvedByMaster(
                flowId, TASK, pairId, "title", TextNode.valueOf("erased"), NOON);
        journal.record(dsl(), row);
        journal.confirm(dsl(), List.of(row));

        pairs.updateState(dsl(), pairId, PairState.SYNCED, PairState.DELETED, null, null, NOON);
        assertThat(pairs.deleteTombstone(dsl(), pairId)).isTrue();

        assertThat(DiscardedValueRows.of(dsl(), pairId))
                .as("a carried deletion is the one outcome nothing undoes (D23), so this is"
                        + " the case the journal exists for — and a cascading key would empty it")
                .hasSize(1);
        assertThat(RunbookCounts.resolutionsByField(dsl(), flowId)).containsEntry("title", 1L);
    }

    @Test
    @DisplayName("RR-6.1: a stopped batch is one row, carrying a field and no discarded value")
    void aStoppedReplayIsOneRowWithNoValue() {
        UUID flowId = newFlow();
        UUID pairId = pair(flowId, "EXT-1").id();

        journal.record(dsl(), DiscardedValue.replayStopped(flowId, TASK, pairId, "title", NOON));

        assertThat(DiscardedValueRows.of(dsl(), pairId)).singleElement().satisfies(stored -> {
            assertThat(stored.value())
                    .as("a stop discards nothing: it declines to lay a history over a target"
                            + " that has moved, and nothing is overwritten")
                    .isNull();
            assertThat(stored.confirmed())
                    .as("no external write follows a stop, so there is nothing to confirm it"
                            + " against — and D113 requires the stop itself to be counted")
                    .isTrue();
        });
        assertThat(RunbookCounts.resolutionsByField(dsl(), flowId)).containsEntry("title", 1L);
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
