package org.tasksyncronizer.core.links;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code link_attachment} as the carrier of what a pair is owed by way of links
 * (LINK-24), rather than of what one creation left out.
 *
 * <p>Two things change with it and both are load-bearing. A row carries its
 * <b>origin</b>, because the load's pass and the poll's pass must not take each
 * other's rows: a load row closed by a poll tick would have the selection
 * reported backfilled on the strength of a pass that never ran (IL-9.8). And a
 * pair may hold more than one row, because a link change on an already-paired
 * record is owed to it just as a creation's missing links are.
 */
class LinkCarrierTest extends AbstractFlowConfigPostgresTest {

    private static final Instant NOW = Instant.parse("2026-09-11T10:00:00Z");
    private static final String TASK = "task";
    private static final Set<SideLabel> EVERY_SIDE = EnumSet.allOf(SideLabel.class);

    private final LinkAttachmentRepository carrier = new LinkAttachmentRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle =
            new PairLifecycle(Clock.fixed(NOW, ZoneOffset.UTC), new PendingOperations());

    @Test
    void aPairMayOweLinksFromItsLoadAndFromALaterChangeAtOnce() {
        UUID flowId = newFlow();
        EntityPair pair = synced(flowId, "EXT-1");

        carrier.record(dsl(), owed(pair, flowId, "EXT-2"), LinkOrigin.LOAD);
        carrier.replace(dsl(), owed(pair, flowId, "EXT-3"), LinkOrigin.APPLICATION);

        assertThat(carrier.attachable(dsl(), flowId, TASK, LinkOrigin.LOAD, EVERY_SIDE, 10))
                .singleElement()
                .satisfies(row -> assertThat(row.pending().links())
                        .containsEntry("parent", List.of("EXT-2")));
        assertThat(carrier.attachable(dsl(), flowId, TASK, LinkOrigin.APPLICATION, EVERY_SIDE, 10))
                .singleElement()
                .satisfies(row -> assertThat(row.pending().links())
                        .containsEntry("parent", List.of("EXT-3")));
    }

    @Test
    void aNewReadReplacesWhatTheApplicationRowOwesRatherThanAddingASecond() {
        // LINK-26: the set in the carrier is the desired one, and the desired
        // one is whatever the source says now. A second row beside it would
        // have a later pass write a target the source has since dropped.
        UUID flowId = newFlow();
        EntityPair pair = synced(flowId, "EXT-1");

        carrier.replace(dsl(), owed(pair, flowId, "EXT-2"), LinkOrigin.APPLICATION);
        carrier.replace(dsl(), owed(pair, flowId, "EXT-3"), LinkOrigin.APPLICATION);

        assertThat(carrier.attachable(dsl(), flowId, TASK, LinkOrigin.APPLICATION, EVERY_SIDE, 10))
                .singleElement()
                .satisfies(row -> assertThat(row.pending().links())
                        .containsEntry("parent", List.of("EXT-3")));
    }

    @Test
    void reReadingAPageDoesNotOverwriteWhatTheLoadRecorded() {
        // A batch re-reading a page it had committed must not re-record: the
        // attachment pass may already be working from the row.
        UUID flowId = newFlow();
        EntityPair pair = synced(flowId, "EXT-1");

        carrier.record(dsl(), owed(pair, flowId, "EXT-2"), LinkOrigin.LOAD);
        carrier.record(dsl(), owed(pair, flowId, "EXT-9"), LinkOrigin.LOAD);

        assertThat(carrier.attachable(dsl(), flowId, TASK, LinkOrigin.LOAD, EVERY_SIDE, 10))
                .singleElement()
                .satisfies(row -> assertThat(row.pending().links())
                        .containsEntry("parent", List.of("EXT-2")));
    }

    @Test
    void closingOneOriginsRowLeavesTheOtherOutstanding() {
        UUID flowId = newFlow();
        EntityPair pair = synced(flowId, "EXT-1");
        carrier.record(dsl(), owed(pair, flowId, "EXT-2"), LinkOrigin.LOAD);
        carrier.replace(dsl(), owed(pair, flowId, "EXT-3"), LinkOrigin.APPLICATION);

        UUID loadRow = carrier.attachable(dsl(), flowId, TASK, LinkOrigin.LOAD, EVERY_SIDE, 10).get(0).rowId();
        carrier.markAttached(dsl(), loadRow, NOW);

        assertThat(carrier.attachable(dsl(), flowId, TASK, LinkOrigin.LOAD, EVERY_SIDE, 10)).isEmpty();
        assertThat(carrier.attachable(dsl(), flowId, TASK, LinkOrigin.APPLICATION, EVERY_SIDE, 10)).hasSize(1);
    }

    @Test
    void anOpenApplicationRowDoesNotHoldTheBackfillOpen() {
        // IL-9.8: carrying a link change to an already-paired record is
        // steady-state work, and a load that waited for it would never finish.
        UUID flowId = newFlow();
        EntityPair pair = synced(flowId, "EXT-1");

        carrier.replace(dsl(), owed(pair, flowId, "EXT-3"), LinkOrigin.APPLICATION);

        assertThat(carrier.outstanding(dsl(), flowId, TASK)).isZero();
    }

    @Test
    void aRowOfASideLeftOutIsNeitherOfferedNorInTheWindow() {
        // APL-13.5, D139: a change's row from a side whose direction is closed
        // stays open, and is filtered in the query — ordered by pair and cut to
        // the limit, the window would otherwise be full of rows nobody may
        // write and hold back the ones behind them.
        UUID flowId = newFlow();
        EntityPair closed = synced(flowId, "EXT-1");
        EntityPair open = synced(flowId, "EXT-2");
        carrier.replace(dsl(), owed(closed, flowId, "EXT-9"), LinkOrigin.APPLICATION);
        carrier.replace(dsl(), new PendingLinks(open.id(), flowId, TASK, SideLabel.B,
                Map.of("parent", List.of("T-EXT-9"))), LinkOrigin.APPLICATION);

        assertThat(carrier.attachable(dsl(), flowId, TASK, LinkOrigin.APPLICATION, Set.of(SideLabel.B), 10))
                .singleElement()
                .satisfies(row -> assertThat(row.pending().pairId()).isEqualTo(open.id()));
        assertThat(carrier.attachable(dsl(), flowId, TASK, LinkOrigin.APPLICATION, Set.of(), 10))
                .as("no side open, nothing offered")
                .isEmpty();
    }

    private PendingLinks owed(EntityPair pair, UUID flowId, String target) {
        return new PendingLinks(pair.id(), flowId, TASK, SideLabel.A,
                Map.of("parent", List.of(target)));
    }

    private static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    private EntityPair synced(UUID flowId, String externalId) {
        EntityPair reserved = pairs.createPending(
                dsl(), new EntityPairIdentity(flowId, TASK, externalId, null), NOW);
        pairs.recordCounterpart(dsl(), reserved.id(), SideLabel.B, "T-" + externalId);
        return lifecycle.transition(dsl(), reserved.id(), PairState.SYNCED);
    }
}
