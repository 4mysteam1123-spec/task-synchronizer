package org.tasksyncronizer.core.conflictconsole;

import com.fasterxml.jackson.databind.node.TextNode;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.changeapplication.DiscardedValue;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRepository;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;

/**
 * OCC-1: the journal of what the platform destroyed, read for an operator — by
 * pair, and by flow grouped by field.
 *
 * <p>The read never becomes a second writer (CR-8): rows are put in through the
 * one writer, {@link DiscardedValueRepository}, exactly as the tick puts them.
 */
class DiscardedValueReadTest extends AbstractFlowConfigPostgresTest {

    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-23T12:00:00Z");

    private final DiscardedValueRepository journal =
            new DiscardedValueRepository(Clock.fixed(NOON.plusSeconds(60), ZoneOffset.UTC));
    private final DiscardedValueRead read = new DiscardedValueRead();

    @Test
    @DisplayName("OCC-1.1: a pair's rows name the field, the event, the moment and the value, newest first")
    void aPairsRowsAreShownNewestFirst() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "EXT-1");
        DiscardedValue older = resolution(flowId, pairId, "title", NOON);
        DiscardedValue newer = resolution(flowId, pairId, "status", NOON.plusSeconds(5));
        journal.record(dsl(), older);
        journal.record(dsl(), newer);
        journal.confirm(dsl(), List.of(older, newer));

        List<DiscardedEntry> rows = read.ofPair(dsl(), pairId);

        assertThat(rows).extracting(DiscardedEntry::canonField).containsExactly("status", "title");
        DiscardedEntry first = rows.getFirst();
        assertThat(first.kind()).isEqualTo("MASTER_RESOLUTION");
        assertThat(first.at()).isEqualTo(NOON.plusSeconds(5));
        assertThat(first.value()).isEqualTo(TextNode.valueOf("what the other side held"));
        assertThat(first.confirmed()).isTrue();
        assertThat(first.pairExists()).isTrue();
    }

    @Test
    @DisplayName("OCC-1.2: an unconfirmed row is told apart from a confirmed one")
    void anUnconfirmedRowIsToldApart() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "EXT-1");
        journal.record(dsl(), resolution(flowId, pairId, "title", NOON));

        DiscardedEntry row = read.ofPair(dsl(), pairId).getFirst();

        assertThat(row.confirmed())
                .as("a row written before the external write and never confirmed after it is"
                        + " a decision taken, not a value destroyed (CR-8.2)")
                .isFalse();
        assertThat(row.confirmedAt()).isNull();
    }

    @Test
    @DisplayName("OCC-1.4: a pair with no rows answers an empty list, not an error")
    void aPairWithNoRowsHasAnEmptyJournal() {
        UUID flowId = newFlow();

        assertThat(read.ofPair(dsl(), newPair(flowId, "EXT-1"))).isEmpty();
    }

    @Test
    @DisplayName("OCC-1.3: the flow's list groups by field and keeps rows of a pair that is gone")
    void theFlowsListKeepsRowsOfAPairThatIsGone() {
        UUID flowId = newFlow();
        UUID alive = newPair(flowId, "EXT-1");
        UUID gone = newPair(flowId, "EXT-2");
        List<DiscardedValue> rows = List.of(
                resolution(flowId, alive, "title", NOON),
                resolution(flowId, alive, "status", NOON.plusSeconds(1)),
                DiscardedValue.discardedByMasterDeletion(
                        flowId, TASK, gone, "title", TextNode.valueOf("an issue"), NOON.plusSeconds(2)));
        rows.forEach(row -> journal.record(dsl(), row));
        journal.confirm(dsl(), rows);
        dsl().deleteFrom(ENTITY_PAIR).where(ENTITY_PAIR.ID.eq(gone)).execute();

        FlowDiscards list = read.ofFlow(dsl(), flowId, NOON.minusSeconds(3600), 100);

        assertThat(list.fields()).extracting(FieldDiscards::canonField)
                .as("the field with more rows first")
                .containsExactly("title", "status");
        FieldDiscards title = list.fields().getFirst();
        assertThat(title.rows()).isEqualTo(2);
        assertThat(title.entries()).extracting(DiscardedEntry::pairId).containsExactly(gone, alive);
        assertThat(title.entries().getFirst().pairExists())
                .as("CR-8.3: the rows outlive the pair, and the list says the pair is gone"
                        + " rather than linking to a card that does not exist")
                .isFalse();
        assertThat(title.entries().get(1).pairExists()).isTrue();
        assertThat(list.truncated()).isFalse();
    }

    @Test
    @DisplayName("OCC-1: the flow's list is bounded by its period and says when it was cut short")
    void theFlowsListIsBoundedAndSaysSo() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "EXT-1");
        UUID otherFlow = newFlow();
        journal.record(dsl(), resolution(flowId, pairId, "before", NOON.minusSeconds(7200)));
        journal.record(dsl(), resolution(flowId, pairId, "a", NOON));
        journal.record(dsl(), resolution(flowId, pairId, "b", NOON.plusSeconds(1)));
        journal.record(dsl(), resolution(flowId, pairId, "c", NOON.plusSeconds(2)));
        journal.record(dsl(), resolution(otherFlow, newPair(otherFlow, "X"), "a", NOON));

        FlowDiscards list = read.ofFlow(dsl(), flowId, NOON.minusSeconds(3600), 2);

        assertThat(list.fields()).flatExtracting(FieldDiscards::entries)
                .extracting(DiscardedEntry::canonField)
                .as("newest first, the period's edge respected, another flow's rows left out")
                .containsExactlyInAnyOrder("c", "b");
        assertThat(list.truncated()).isTrue();
        assertThat(list.fields()).extracting(FieldDiscards::canonField, FieldDiscards::rows)
                .as("the count per field is the database's over the period, not the page's:"
                        + " a field the page cut is still named, with its count")
                .containsExactlyInAnyOrder(
                        tuple("a", 1L),
                        tuple("b", 1L),
                        tuple("c", 1L));
        assertThat(list.totalRows()).isEqualTo(3);
    }

    private static DiscardedValue resolution(UUID flowId, UUID pairId, String field, Instant at) {
        return DiscardedValue.resolvedByMaster(
                flowId, TASK, pairId, field, TextNode.valueOf("what the other side held"), at);
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    private static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }

    private static UUID newPair(UUID flowId, String externalId) {
        return new EntityPairRepository()
                .createPending(dsl(), new EntityPairIdentity(flowId, TASK, null, externalId), NOON)
                .id();
    }
}
