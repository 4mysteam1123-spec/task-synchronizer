package org.tasksyncronizer.core.pair;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 2.1, 2.2, 2.3, 2.4 and tests 8.10, 8.11 of {@code deletions}: the entry
 * point a pair takes into {@code DELETED} (DEL-3, PAIR-16, PAIR-19.4).
 *
 * <p>One entry point rather than four call sites, for the reason
 * {@link PairLifecycle} exists at all: a pair deleted on both sides may be
 * resting in any of the four states, and only one of those four — {@code
 * DEFERRED} — also carries operation rows that have to be closed in the same
 * unit of work. Left to the caller, that coupling is a step somebody forgets on
 * the day they add the fifth call site, and a {@code DELETED} pair with open
 * {@code pending_operation} rows is work nothing will ever execute: the expiry
 * sweep does not look at that state, and PAIR-10 forbids recording any further
 * wait for it.
 */
class PairDeletionTest extends AbstractPairPostgresTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-09-14T10:00:00Z"));
    private final InMemoryDeferredOperations operations = new InMemoryDeferredOperations();
    private final PairLifecycle lifecycle = new PairLifecycle(clock, operations);
    private final EntityPairRepository pairs = new EntityPairRepository();

    @Test
    void aSyncedPairDeletedOnBothSidesBecomesATombstone() {
        EntityPair pair = synced(newFlow());

        EntityPair deleted = lifecycle.markDeleted(dsl(), pair.id());

        assertThat(deleted.state()).isEqualTo(PairState.DELETED);
        assertThat(pairs.find(dsl(), pair.id()))
                .as("the row survives the deletion; that is what a tombstone is (DEL-2)")
                .isPresent();
    }

    @Test
    void aPairHoldingAnUnsettledConflictGoesStraightToDeleted() {
        // DEL-3.1: the argument about values has lost its subject. Routing it
        // through SYNCED would record "the sides agree" about a pair neither
        // side has.
        EntityPair pair = synced(newFlow());
        lifecycle.transition(dsl(), pair.id(), PairState.NEEDS_ATTENTION);

        assertThat(lifecycle.markDeleted(dsl(), pair.id()).state()).isEqualTo(PairState.DELETED);
    }

    @Test
    void aPairParkedOnAFailureGoesStraightToDeleted() {
        EntityPair pair = synced(newFlow());
        lifecycle.transition(dsl(), pair.id(), PairState.ERROR);

        assertThat(lifecycle.markDeleted(dsl(), pair.id()).state()).isEqualTo(PairState.DELETED);
    }

    @Test
    void aDeferredPairLeavesNoOperationOpenBehindIt() {
        // DEL-3.2, PAIR-19.4: the transition and the closing of the pair's
        // operations are one unit of work. A DELETED pair with open rows is
        // work nobody will ever execute — the expiry sweep does not look at
        // that state, and PAIR-10 forbids recording a further wait for it.
        EntityPair pair = synced(newFlow());
        lifecycle.defer(dsl(), pair.id(), "a link target that no longer exists");

        EntityPair deleted = lifecycle.markDeleted(dsl(), pair.id());

        assertThat(deleted.state()).isEqualTo(PairState.DELETED);
        assertThat(operations.unresolvedFor(dsl(), pair.id())).isEmpty();
    }

    @Test
    void aSuppressedPairWhoseRecordIsGoneStaysSuppressed() {
        // DEL-3.4: a suppressed pair has no counterpart, so there is nothing to
        // carry and nothing to make a tombstone of.
        EntityPair pair = pending(newFlow());
        lifecycle.skip(dsl(), pair.id(), 1L);

        assertThatThrownBy(() -> lifecycle.markDeleted(dsl(), pair.id()))
                .isInstanceOf(IllegalPairTransitionException.class);

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.SKIPPED);
    }

    @Test
    void aPendingPairIsNotATombstoneEither() {
        // DEL-14: a pair whose source vanished before its counterpart was
        // created may never have had a second side at all, and a tombstone says
        // the record is gone from both. Its outcome is ERROR with
        // CREATE_UNCONFIRMED, decided by the pass and not by this entry point.
        EntityPair pair = pending(newFlow());

        assertThatThrownBy(() -> lifecycle.markDeleted(dsl(), pair.id()))
                .isInstanceOf(IllegalPairTransitionException.class);

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.PENDING);
    }

    @Test
    void aDeferredPairIsRefusedTheGeneralTransitionEntryPointAndToldWhichOneToUse() {
        // PAIR-19.2: DEFERRED -> DELETED is now a transition D12 defines, so
        // the general entry point would accept it on the table alone — and
        // would leave the pair's operation rows open. The refusal has to name
        // the entry point that does not.
        EntityPair pair = synced(newFlow());
        lifecycle.defer(dsl(), pair.id(), "a link target");

        assertThatThrownBy(() -> lifecycle.transition(dsl(), pair.id(), PairState.DELETED))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("markDeleted");

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.DEFERRED);
        assertThat(operations.unresolvedFor(dsl(), pair.id())).hasSize(1);
    }

    private EntityPair pending(UUID flowId) {
        return lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, "task", UUID.randomUUID().toString(), null));
    }

    private EntityPair synced(UUID flowId) {
        EntityPair pair = pending(flowId);
        return lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
    }
}
