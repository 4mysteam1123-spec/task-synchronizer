package org.tasksyncronizer.core.pair;

import org.jooq.DSLContext;
import org.jooq.ExecuteContext;
import org.jooq.ExecuteListener;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.jooq.impl.DefaultConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PAIR-26: a pair carries, per side, the moment from which that side owes a
 * pass through the applying half (D150) — set by a verdict on the pair's
 * incident, settled by an answer and never by an attempt.
 */
class PairRereadDebtTest extends AbstractPairPostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-26T12:00:00Z");

    private final MutableClock clock = new MutableClock(NOON);
    private final PairLifecycle lifecycle = new PairLifecycle(clock, new InMemoryDeferredOperations());
    private final EntityPairRepository pairs = new EntityPairRepository();

    @Test
    @DisplayName("PAIR-24.1: a retried pair with a snapshot goes back to SYNCED owing a re-read")
    void aRetryOwesTheReadInTheSameBreath() {
        UUID flowId = newFlow();
        EntityPair pair = snapshotted(flowId, "EXT-1");
        lifecycle.transition(dsl(), pair.id(), PairState.ERROR);

        EntityPair retried = lifecycle.retryOwingReread(dsl(), pair.id(), SideLabel.B);

        assertThat(retried.state()).isEqualTo(PairState.SYNCED);
        assertThat(pairs.rereadOwed(dsl(), pair.id(), SideLabel.B)).contains(NOON);
        assertThat(pairs.rereadOwed(dsl(), pair.id(), SideLabel.A))
                .as("the other side is read by the applying half itself, if the owed one moved")
                .isEmpty();
    }

    @Test
    @DisplayName("PAIR-26: a retried pair with no snapshot goes back to PENDING and owes nothing")
    void aPendingPairOwesNothing() {
        UUID flowId = newFlow();
        EntityPair pair = lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, "task", "EXT-2", null));
        lifecycle.transition(dsl(), pair.id(), PairState.ERROR);

        EntityPair retried = lifecycle.retryOwingReread(dsl(), pair.id(), SideLabel.A);

        assertThat(retried.state()).isEqualTo(PairState.PENDING);
        assertThat(pairs.rereadOwed(dsl(), pair.id(), SideLabel.A))
                .as("the creation path is its executor (IL-21)")
                .isEmpty();
    }

    @Test
    @DisplayName("PAIR-26.1: the retry and the debt are one unit of work")
    void aTornWriteLeavesNeitherHalf() {
        UUID flowId = newFlow();
        EntityPair pair = snapshotted(flowId, "EXT-3");
        lifecycle.transition(dsl(), pair.id(), PairState.ERROR);

        assertThatThrownBy(() -> lifecycle.retryOwingReread(failingOnTheDebt(), pair.id(), SideLabel.B))
                .isInstanceOf(RuntimeException.class);

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state())
                .as("a pair back in SYNCED with no debt is exactly today's defect: nobody carries the"
                        + " verdict out any more")
                .isEqualTo(PairState.ERROR);
        assertThat(pairs.rereadOwed(dsl(), pair.id(), SideLabel.B)).isEmpty();
    }

    @Test
    @DisplayName("PAIR-26.2: a second verdict does not move a standing debt forward")
    void aStandingDebtKeepsItsMoment() {
        UUID flowId = newFlow();
        EntityPair pair = snapshotted(flowId, "EXT-4");
        lifecycle.oweReread(dsl(), flowId, List.of(pair.id()), SideLabel.B);

        clock.advance(java.time.Duration.ofHours(1));
        lifecycle.oweReread(dsl(), flowId, List.of(pair.id()), SideLabel.B);

        assertThat(pairs.rereadOwed(dsl(), pair.id(), SideLabel.B))
                .as("the oldest debt goes first; moved, every new decision would send the pair to the"
                        + " back of the queue")
                .contains(NOON);
    }

    @Test
    @DisplayName("PAIR-26: a side the incident does not name owes on both sides")
    void noSideOwesBoth() {
        UUID flowId = newFlow();
        EntityPair pair = snapshotted(flowId, "EXT-5");

        lifecycle.oweReread(dsl(), flowId, List.of(pair.id()), null);

        assertThat(pairs.rereadOwed(dsl(), pair.id(), SideLabel.A)).contains(NOON);
        assertThat(pairs.rereadOwed(dsl(), pair.id(), SideLabel.B)).contains(NOON);
    }

    @Test
    @DisplayName("PAIR-26: SYNCED and DEFERRED pairs owe; PENDING, SKIPPED and DELETED do not")
    void onlyPairsThatCanGoThroughOwe() {
        UUID flowId = newFlow();
        EntityPair synced = snapshotted(flowId, "EXT-6");
        EntityPair deferred = snapshotted(flowId, "EXT-7");
        lifecycle.defer(dsl(), deferred.id(), "parent:EXT-99");
        EntityPair pending = lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, "task", "EXT-8", null));
        EntityPair skipped = lifecycle.createPending(
                dsl(), new EntityPairIdentity(flowId, "task", "EXT-9", null));
        lifecycle.skip(dsl(), skipped.id(), 1);
        EntityPair deleted = snapshotted(flowId, "EXT-10");
        lifecycle.markDeleted(dsl(), deleted.id());

        int owed = lifecycle.oweReread(dsl(), flowId,
                List.of(synced.id(), deferred.id(), pending.id(), skipped.id(), deleted.id()), SideLabel.A);

        assertThat(owed).isEqualTo(2);
        assertThat(pairs.rereadOwed(dsl(), synced.id(), SideLabel.A)).isPresent();
        assertThat(pairs.rereadOwed(dsl(), deferred.id(), SideLabel.A)).isPresent();
        assertThat(pairs.rereadOwed(dsl(), pending.id(), SideLabel.A)).isEmpty();
        assertThat(pairs.rereadOwed(dsl(), skipped.id(), SideLabel.A)).isEmpty();
        assertThat(pairs.rereadOwed(dsl(), deleted.id(), SideLabel.A)).isEmpty();
    }

    @Test
    @DisplayName("CD-23.8: a read made before the debt was owed does not settle it")
    void aReadOlderThanTheDebtSettlesNothing() {
        UUID flowId = newFlow();
        EntityPair pair = snapshotted(flowId, "EXT-11");
        lifecycle.oweReread(dsl(), flowId, List.of(pair.id()), SideLabel.B);

        assertThat(pairs.settleReread(dsl(), pair.id(), SideLabel.B, NOON.minusSeconds(1))).isFalse();
        assertThat(pairs.rereadOwed(dsl(), pair.id(), SideLabel.B)).contains(NOON);

        assertThat(pairs.settleReread(dsl(), pair.id(), SideLabel.B, NOON)).isTrue();
        assertThat(pairs.rereadOwed(dsl(), pair.id(), SideLabel.B)).isEmpty();
    }

    @Test
    @DisplayName("CD-23.3: the oldest debts come first, and the bound reaches the query")
    void owedRereadsAreOldestFirstAndBounded() {
        UUID flowId = newFlow();
        EntityPair later = snapshotted(flowId, "EXT-12");
        EntityPair earlier = snapshotted(flowId, "EXT-13");
        EntityPair latest = snapshotted(flowId, "EXT-14");
        lifecycle.oweReread(dsl(), flowId, List.of(earlier.id()), SideLabel.A);
        clock.advance(java.time.Duration.ofMinutes(1));
        lifecycle.oweReread(dsl(), flowId, List.of(later.id()), SideLabel.B);
        clock.advance(java.time.Duration.ofMinutes(1));
        lifecycle.oweReread(dsl(), flowId, List.of(latest.id()), SideLabel.B);

        List<OwedReread> owed = pairs.owedRereads(dsl(), flowId, 2);

        assertThat(owed).extracting(debt -> debt.pair().id()).containsExactly(earlier.id(), later.id());
        assertThat(owed).extracting(OwedReread::side).containsExactly(SideLabel.A, SideLabel.B);
        assertThat(owed.get(0).owedSince()).isEqualTo(NOON);
    }

    private EntityPair snapshotted(UUID flowId, String externalId) {
        EntityPair pair = lifecycle.createPending(
                dsl(), new EntityPairIdentity(flowId, "task", externalId, "B-" + externalId));
        canonize(pair.id());
        return lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
    }

    /** A connection that falls over on the statement writing the debt, after the retry went out. */
    private static DSLContext failingOnTheDebt() {
        DefaultConfiguration configuration = new DefaultConfiguration();
        configuration.set(dataSource());
        configuration.set(SQLDialect.POSTGRES);
        configuration.set(new ExecuteListener() {
            @Override
            public void executeStart(ExecuteContext ctx) {
                if (Optional.ofNullable(ctx.sql()).orElse("").contains("reread_owed")
                        && ctx.sql().startsWith("update")) {
                    throw new IllegalStateException("the node stopped between the two writes");
                }
            }
        });
        return DSL.using(configuration);
    }
}
