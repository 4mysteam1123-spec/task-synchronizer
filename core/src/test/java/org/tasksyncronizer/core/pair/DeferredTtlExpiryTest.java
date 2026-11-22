package org.tasksyncronizer.core.pair;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 3.5 and tests 6.9, 6.9a, 6.9b: what expiry of the deferred-work TTL
 * does, and what its clock is (D30, D12).
 */
class DeferredTtlExpiryTest extends AbstractPairPostgresTest {

    private static final Duration TTL = Duration.ofHours(24);

    private final MutableClock clock = new MutableClock(Instant.parse("2026-08-19T10:00:00Z"));
    private final InMemoryDeferredOperations operations = new InMemoryDeferredOperations();
    private final PairLifecycle lifecycle = new PairLifecycle(clock, operations);
    private final EntityPairRepository pairs = new EntityPairRepository();

    @Test
    void anElapsedTtlMovesAPairToErrorWhicheverStateItWasDeferredFrom() {
        UUID flowId = newFlow();
        EntityPair fromPending = deferred(pending(flowId), "parent");
        EntityPair fromSynced = deferred(synced(flowId), "lookup source");

        clock.advance(TTL.plusMinutes(1));

        assertThat(lifecycle.expireDeferredPairs(dsl(), flowId, TTL))
                .extracting(expired -> expired.pair().id())
                .containsExactlyInAnyOrder(fromPending.id(), fromSynced.id());
        assertThat(pairs.find(dsl(), fromPending.id()).orElseThrow().state())
                .isEqualTo(PairState.ERROR);
        assertThat(pairs.find(dsl(), fromSynced.id()).orElseThrow().state())
                .isEqualTo(PairState.ERROR);
    }

    @Test
    void aWaitStillInsideTheTtlDoesNotExpire() {
        UUID flowId = newFlow();
        EntityPair pair = deferred(synced(flowId), "lookup source");

        clock.advance(TTL.minusMinutes(1));

        assertThat(lifecycle.expireDeferredPairs(dsl(), flowId, TTL)).isEmpty();
        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.DEFERRED);
    }

    @Test
    void expiryDoesNotResumeThePairEvenThoughItClearsItsRows() {
        // Closing a pair's rows on expiry must not read as "nothing left to
        // wait for, resume": resumption follows dependencies that appeared,
        // expiry follows dependencies that never did.
        UUID flowId = newFlow();
        EntityPair pair = deferred(synced(flowId), "lookup source");
        clock.advance(TTL.plusMinutes(1));

        lifecycle.expireDeferredPairs(dsl(), flowId, TTL);

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state())
                .as("never back to deferred_from")
                .isEqualTo(PairState.ERROR);
        assertThat(lifecycle.resumeReadyPairs(dsl(), flowId))
                .as("and a later sweep does not pick it up either")
                .isEmpty();
    }

    @Test
    void resolvingThoseSameRowsNormallyDoesResumeThePair() {
        UUID flowId = newFlow();
        EntityPair pair = synced(flowId);
        DeferredOperation waiting = defer(pair, "lookup source");
        clock.advance(TTL.plusMinutes(1));

        lifecycle.dependencyAvailable(dsl(), waiting.id());

        assertThat(lifecycle.resumeReadyPairs(dsl(), flowId))
                .extracting(EntityPair::state)
                .containsExactly(PairState.SYNCED);
    }

    @Test
    void expiringAPairClosesEveryWaitItStillHasAndALaterResolutionDoesNotMoveIt() {
        UUID flowId = newFlow();
        EntityPair pair = synced(flowId);
        defer(pair, "old");
        clock.advance(TTL.minusHours(1));
        DeferredOperation younger = defer(pair, "young");

        clock.advance(Duration.ofHours(2));
        lifecycle.expireDeferredPairs(dsl(), flowId, TTL);

        assertThat(operations.unresolvedFor(dsl(), pair.id()))
                .as("none left outstanding against a pair that is no longer DEFERRED")
                .isEmpty();
        assertThat(operations.isAbandoned(younger.id()))
                .as("the younger one is marked abandoned rather than silently removed")
                .isTrue();

        lifecycle.dependencyAvailable(dsl(), younger.id());
        assertThat(lifecycle.resumeReadyPairs(dsl(), flowId)).isEmpty();
        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.ERROR);
    }

    @Test
    void theClockFollowsTheOldestUnresolvedWaitNotTheEntryIntoDeferred() {
        UUID flowId = newFlow();
        EntityPair pair = synced(flowId);
        DeferredOperation first = defer(pair, "first");

        // Long after the pair entered DEFERRED, the original dependency
        // resolves and a fresh one is recorded in its place.
        clock.advance(TTL.minusMinutes(5));
        lifecycle.dependencyAvailable(dsl(), first.id());
        defer(pair, "second");
        clock.advance(Duration.ofMinutes(10));

        assertThat(lifecycle.expireDeferredPairs(dsl(), flowId, TTL))
                .as("a pair whose every live wait is inside the TTL does not expire, however long"
                        + " ago it entered DEFERRED")
                .isEmpty();
        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.DEFERRED);

        clock.advance(TTL);
        assertThat(lifecycle.expireDeferredPairs(dsl(), flowId, TTL))
                .as("and does expire once that remaining wait exceeds it")
                .hasSize(1);
    }

    private EntityPair pending(UUID flowId) {
        return lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, "task", UUID.randomUUID().toString(), null));
    }

    private EntityPair synced(UUID flowId) {
        EntityPair pair = pending(flowId);
        return lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
    }

    private EntityPair deferred(EntityPair pair, String dependency) {
        return lifecycle.defer(dsl(), pair.id(), dependency);
    }

    private DeferredOperation defer(EntityPair pair, String dependency) {
        lifecycle.defer(dsl(), pair.id(), dependency);
        return operations.unresolvedFor(dsl(), pair.id()).stream()
                .filter(operation -> operation.dependency().equals(dependency))
                .findFirst()
                .orElseThrow();
    }
}
