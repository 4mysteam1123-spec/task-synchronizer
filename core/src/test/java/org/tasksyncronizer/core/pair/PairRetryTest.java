package org.tasksyncronizer.core.pair;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 4.0 (PAIR-24): retrying a stuck pair, and why the target is the entry
 * point's to choose rather than the caller's.
 *
 * <p>{@code PENDING} is not a general "try again" state. It means "no
 * counterpart yet, no first snapshot written", and it is where the creation
 * path works from — so a pair that was {@code SYNCED} and failed on an update,
 * sent there, would be created a second time and take its first snapshot from
 * the state that creation applied (D87), losing the baseline every later
 * three-way comparison is made against.
 */
class PairRetryTest extends AbstractPairPostgresTest {

    private static final Instant NOW = Instant.parse("2026-09-05T12:00:00Z");

    private final PairLifecycle lifecycle = new PairLifecycle(
            Clock.fixed(NOW, ZoneOffset.UTC), new InMemoryDeferredOperations());
    private final EntityPairRepository pairs = new EntityPairRepository();

    @Test
    void aPairThatHasASnapshotGoesBackToSyncedWithoutTheSnapshotMoving() {
        UUID flowId = newFlow();
        EntityPair pair = snapshotted(flowId, "EXT-1");
        lifecycle.transition(dsl(), pair.id(), PairState.ERROR);
        String hashBefore = snapshotOf(pair.id()).fieldHashes().get("title");

        EntityPair retried = lifecycle.retry(dsl(), pair.id());

        assertThat(retried.state())
                .as("SYNCED means 'no open problem', not 'the sides are equal' (PAIR-5)")
                .isEqualTo(PairState.SYNCED);
        assertThat(snapshotOf(pair.id()).fieldHashes().get("title"))
                .as("the untransferred change stays outstanding, so the next tick finds it again"
                        + " — the mechanic PAIR-6 uses for a suppressed operation (D106)")
                .isEqualTo(hashBefore);
    }

    @Test
    void aPairParkedInNeedsAttentionWithASnapshotAlsoGoesBackToSynced() {
        UUID flowId = newFlow();
        EntityPair pair = snapshotted(flowId, "EXT-2");
        lifecycle.transition(dsl(), pair.id(), PairState.NEEDS_ATTENTION);

        assertThat(lifecycle.retry(dsl(), pair.id()).state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    void aPairThatNeverHadASnapshotGoesBackToPending() {
        UUID flowId = newFlow();
        EntityPair pair = lifecycle.createPending(
                dsl(), new EntityPairIdentity(flowId, "task", "EXT-3", null));
        lifecycle.transition(dsl(), pair.id(), PairState.ERROR);

        EntityPair retried = lifecycle.retry(dsl(), pair.id());

        assertThat(retried.state())
                .as("creation never completed, so the creation path is what has to run again")
                .isEqualTo(PairState.PENDING);
    }

    /**
     * PAIR-24.3: the choice is a rule, and two callers making it themselves
     * would eventually differ in a way nothing detects afterwards — the pair
     * would simply have been created twice.
     */
    @Test
    void theTargetCannotBeChosenByTheCaller() {
        UUID flowId = newFlow();
        EntityPair pair = snapshotted(flowId, "EXT-4");
        lifecycle.transition(dsl(), pair.id(), PairState.ERROR);

        assertThatThrownBy(() -> lifecycle.transition(dsl(), pair.id(), PairState.SYNCED))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("retry");
        assertThatThrownBy(() -> lifecycle.transition(dsl(), pair.id(), PairState.PENDING))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("retry");
    }

    /** The one extension D12 gains, and the one it deliberately does not. */
    @Test
    void d12GainsErrorToPendingAndNotNeedsAttentionToPending() {
        assertThat(PairTransitions.isAllowed(PairState.ERROR, PairState.PENDING)).isTrue();
        assertThat(PairTransitions.isAllowed(PairState.NEEDS_ATTENTION, PairState.PENDING))
                .as("a pair parked in NEEDS_ATTENTION has a snapshot by construction: it got there"
                        + " from SYNCED, which it reached by being created")
                .isFalse();
    }

    /** A pair that is not stuck has nothing to retry, and saying so beats guessing. */
    @Test
    void retryingAPairThatIsNotStuckIsRefused() {
        UUID flowId = newFlow();
        EntityPair pair = snapshotted(flowId, "EXT-5");

        assertThatThrownBy(() -> lifecycle.retry(dsl(), pair.id()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SYNCED");
    }

    private EntityPair snapshotted(UUID flowId, String externalId) {
        EntityPair pair = lifecycle.createPending(
                dsl(), new EntityPairIdentity(flowId, "task", externalId, null));
        canonize(pair.id());
        return lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
    }

    private EntityPairSnapshot snapshotOf(UUID pairId) {
        return new EntityPairSnapshotRepository(dsl()).findById(pairId).orElseThrow();
    }

    static List<PairState> parked() {
        return List.of(PairState.ERROR, PairState.NEEDS_ATTENTION);
    }
}
