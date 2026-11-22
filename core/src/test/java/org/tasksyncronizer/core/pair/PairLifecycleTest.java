package org.tasksyncronizer.core.pair;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 2.1-2.4, 3.1, 3.4, 4.1-4.3, 5.1-5.2 and tests 6.4, 6.5, 6.10: the
 * guarded transition entry point every capability drives pair state through.
 */
class PairLifecycleTest extends AbstractPairPostgresTest {

    private static final Instant NOW = Instant.parse("2026-08-19T10:00:00Z");

    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle =
            new PairLifecycle(Clock.fixed(NOW, ZoneOffset.UTC), new InMemoryDeferredOperations());

    private EntityPair newPending() {
        UUID flowId = newFlow();
        return lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, "task", UUID.randomUUID().toString(), null));
    }

    @Test
    void aNewCandidateEntersPending() {
        EntityPair pair = newPending();

        assertThat(pair.state()).isEqualTo(PairState.PENDING);
        assertThat(pair.stateEnteredAt()).isEqualTo(NOW);
    }

    @Test
    void pendingResolvesToSyncedWhenTheCounterpartIsCreated() {
        EntityPair pair = newPending();

        EntityPair synced = lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);

        assertThat(synced.state()).isEqualTo(PairState.SYNCED);
        assertThat(pairs.find(dsl(), pair.id())).contains(synced);
    }

    @Test
    void pendingResolvesToErrorWhenTheAttemptFails() {
        EntityPair pair = newPending();

        assertThat(lifecycle.transition(dsl(), pair.id(), PairState.ERROR).state())
                .isEqualTo(PairState.ERROR);
    }

    @Test
    void pendingResolvesToSkippedAndRecordsTheConfigurationVersionItWasSuppressedUnder() {
        EntityPair pair = newPending();

        EntityPair skipped = lifecycle.skip(dsl(), pair.id(), 7L);

        assertThat(skipped.state()).isEqualTo(PairState.SKIPPED);
        assertThat(skipped.skipConfigVersion()).isEqualTo(7L);
    }

    @Test
    void anUnconflictedSingleSideChangeLeavesThePairSynced() {
        EntityPair pair = newPending();
        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);

        EntityPair after = lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);

        assertThat(after.state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    void anUnresolvedConflictEscalatesToNeedsAttention() {
        EntityPair pair = newPending();
        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);

        assertThat(lifecycle.transition(dsl(), pair.id(), PairState.NEEDS_ATTENTION).state())
                .isEqualTo(PairState.NEEDS_ATTENTION);
    }

    @Test
    void aFailureOutsideThePairsOwnDataMovesItToErrorAndTheRetryRecoversIt() {
        EntityPair pair = newPending();
        canonize(pair.id());
        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);

        lifecycle.transition(dsl(), pair.id(), PairState.ERROR);
        // Through retry rather than a bare transition: where a stuck pair goes
        // back to depends on whether it ever had a snapshot, and that is the
        // lifecycle's choice and not the caller's (PAIR-24).
        EntityPair recovered = lifecycle.retry(dsl(), pair.id());

        assertThat(recovered.state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    void anOperatorResolutionTakesNeedsAttentionBackToSynced() {
        EntityPair pair = newPending();
        canonize(pair.id());
        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
        lifecycle.transition(dsl(), pair.id(), PairState.NEEDS_ATTENTION);

        assertThat(lifecycle.retry(dsl(), pair.id()).state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    void bothSidesDeletedMovesThePairToDeletedAndTheRowStaysQueryable() {
        EntityPair pair = newPending();
        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);

        lifecycle.transition(dsl(), pair.id(), PairState.DELETED);

        assertThat(pairs.find(dsl(), pair.id()))
                .as("a DELETED pair is a tombstone, not a missing row")
                .isPresent()
                .get()
                .extracting(EntityPair::state)
                .isEqualTo(PairState.DELETED);
        assertThat(pairs.find(dsl(), UUID.randomUUID()))
                .as("and is distinguishable from a pair that never existed")
                .isEmpty();
    }

    @Test
    void aTombstoneWhoseRecordCameBackOnBothSidesResumes() {
        // PAIR-18.3: back on both sides, the pair simply resumes against the
        // snapshot the tombstone kept. One side back is a rebinding (PAIR-27).
        EntityPair restored = deletedPair();

        assertThat(lifecycle.transition(dsl(), restored.id(), PairState.SYNCED).state())
                .isEqualTo(PairState.SYNCED);
    }

    @Test
    void aTombstoneIsNeverParkedOnAnOperator() {
        // PAIR-18.2: a pair in NEEDS_ATTENTION has a snapshot, a retry returns
        // it to SYNCED naming a record that is gone, and reconciliation would
        // then carry that "deletion" over the record that came back (DEL-7.1).
        // A pair whose restore is off stays a tombstone with an incident.
        EntityPair flaggedOff = deletedPair();

        assertThatThrownBy(() -> lifecycle.transition(dsl(), flaggedOff.id(), PairState.NEEDS_ATTENTION))
                .isInstanceOf(IllegalPairTransitionException.class);
        assertThat(pairs.find(dsl(), flaggedOff.id()).orElseThrow().state()).isEqualTo(PairState.DELETED);
    }

    @Test
    void anUndefinedTransitionRaisesWritesNothingAndLeavesThePairWhereItWas() {
        // From PENDING rather than from a parked state: leaving ERROR or
        // NEEDS_ATTENTION is refused earlier and for a different reason — the
        // target is retry's to choose (PAIR-24) — and this test is about the
        // closed table itself.
        EntityPair pending = newPending();

        assertThatThrownBy(() -> lifecycle.transition(dsl(), pending.id(), PairState.DELETED))
                .isInstanceOf(IllegalPairTransitionException.class);

        assertThat(pairs.find(dsl(), pending.id()))
                .as("not reported as a successful no-op, and nothing written")
                .contains(pending);
    }

    @Test
    void noTransitionRemovesThePairsRow() {
        EntityPair pair = newPending();
        long before = countPairs();

        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
        lifecycle.transition(dsl(), pair.id(), PairState.DELETED);
        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);

        assertThat(countPairs()).isEqualTo(before);
    }

    @Test
    void transitioningAPairThatDoesNotExistRaises() {
        assertThatThrownBy(() -> lifecycle.transition(dsl(), UUID.randomUUID(), PairState.SYNCED))
                .isInstanceOf(UnknownEntityPairException.class);
    }

    private EntityPair deletedPair() {
        EntityPair pair = newPending();
        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
        return lifecycle.transition(dsl(), pair.id(), PairState.DELETED);
    }

    private static long countPairs() {
        return dsl().fetchCount(
                org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR);
    }
}
