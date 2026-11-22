package org.tasksyncronizer.core.pair;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 3.2, 3.2a, 3.2b, 3.3 and tests 6.6, 6.7, 6.7a: the coupling between
 * the deferred operations of a pair and the pair's own state (D12, D28, F11).
 */
class PairDeferralTest extends AbstractPairPostgresTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-08-19T10:00:00Z"));
    private final InMemoryDeferredOperations operations = new InMemoryDeferredOperations();
    private final PairLifecycle lifecycle = new PairLifecycle(clock, operations);
    private final EntityPairRepository pairs = new EntityPairRepository();

    @Test
    void aChildArrivingBeforeItsParentIsDeferredRatherThanCreatedBrokenOrErrored() {
        EntityPair child = pending(newFlow());

        EntityPair deferred = lifecycle.defer(dsl(), child.id(), "parent pair does not exist yet");

        assertThat(deferred.state()).isEqualTo(PairState.DEFERRED);
        assertThat(deferred.deferredFrom()).isEqualTo(PairState.PENDING);
    }

    @Test
    void aPairDeferredOutOfPendingReturnsToPendingNotToSynced() {
        UUID flowId = newFlow();
        EntityPair child = pending(flowId);
        DeferredOperation waiting = operationFor(child, "parent");

        lifecycle.dependencyAvailable(dsl(), waiting.id());

        assertThat(lifecycle.resumeReadyPairs(dsl(), flowId))
                .singleElement()
                .extracting(EntityPair::state)
                .as("a pair that was never created is not synchronized (D12, requirements v2.11)")
                .isEqualTo(PairState.PENDING);
    }

    @Test
    void aPairDeferredOutOfSyncedReturnsToSynced() {
        UUID flowId = newFlow();
        EntityPair pair = synced(flowId);
        DeferredOperation waiting = operationFor(pair, "cross-flow lookup source");

        lifecycle.dependencyAvailable(dsl(), waiting.id());

        assertThat(lifecycle.resumeReadyPairs(dsl(), flowId))
                .singleElement()
                .extracting(EntityPair::state)
                .isEqualTo(PairState.SYNCED);
    }

    @Test
    void aPairWithTwoUnresolvedDependenciesStaysDeferredUntilBothResolve() {
        UUID flowId = newFlow();
        EntityPair pair = synced(flowId);
        DeferredOperation first = operationFor(pair, "first");
        DeferredOperation second = operationFor(pair, "second");

        lifecycle.dependencyAvailable(dsl(), first.id());
        assertThat(lifecycle.resumeReadyPairs(dsl(), flowId)).isEmpty();
        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.DEFERRED);

        lifecycle.dependencyAvailable(dsl(), second.id());
        assertThat(lifecycle.resumeReadyPairs(dsl(), flowId)).hasSize(1);
    }

    @Test
    void takingOnAFurtherDependencyWhileAlreadyDeferredIsNotATransition() {
        EntityPair pair = synced(newFlow());
        EntityPair deferred = lifecycle.defer(dsl(), pair.id(), "first");
        clock.advance(Duration.ofMinutes(5));

        EntityPair after = lifecycle.defer(dsl(), pair.id(), "second");

        assertThat(after.state()).isEqualTo(PairState.DEFERRED);
        assertThat(after.deferredFrom()).isEqualTo(PairState.SYNCED);
        assertThat(after.stateEnteredAt())
                .as("the pair did not move, so how long it has been here must not be rewritten")
                .isEqualTo(deferred.stateEnteredAt());
    }

    @Test
    void aDependencyIsNotRecordedForAPairInAParkedState() {
        // The concrete case is the D69 automatic retry of an ERROR pair that
        // cannot complete for want of a dependency: it leaves the pair parked,
        // to be attempted again, rather than overwriting why it was parked.
        EntityPair inError = synced(newFlow());
        lifecycle.transition(dsl(), inError.id(), PairState.ERROR);

        assertThatThrownBy(() -> lifecycle.defer(dsl(), inError.id(), "a dependency"))
                .isInstanceOf(IllegalPairTransitionException.class);

        assertThat(pairs.find(dsl(), inError.id()).orElseThrow().state()).isEqualTo(PairState.ERROR);
        assertThat(operations.hasAnyRecordFor(inError.id()))
                .as("a refused deferral leaves no orphan operation behind either")
                .isFalse();
    }

    @Test
    void aDependencyIsNotRecordedForAPairAwaitingAnOperator() {
        EntityPair parked = synced(newFlow());
        lifecycle.transition(dsl(), parked.id(), PairState.NEEDS_ATTENTION);

        assertThatThrownBy(() -> lifecycle.defer(dsl(), parked.id(), "a dependency"))
                .isInstanceOf(IllegalPairTransitionException.class);

        assertThat(pairs.find(dsl(), parked.id()).orElseThrow().state())
                .isEqualTo(PairState.NEEDS_ATTENTION);
    }

    @Test
    void aCycleDoesNotReProbeADependencyThatWasNeverRecordedAsAvailable() {
        UUID flowId = newFlow();
        EntityPair pair = synced(flowId);
        operationFor(pair, "a parent that has since been created in the outside world");

        // Two cycles run. The dependency exists as far as the outside world is
        // concerned; nothing recorded it, so nothing resumes (D28).
        assertThat(lifecycle.resumeReadyPairs(dsl(), flowId)).isEmpty();
        assertThat(lifecycle.resumeReadyPairs(dsl(), flowId)).isEmpty();
        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.DEFERRED);
    }

    @Test
    void aDependencyRecordedByAnotherFlowsJobWritesNoPairRowAndIsAppliedByTheOwningFlowsNextTick() {
        UUID owningFlow = newFlow();
        UUID observingFlow = newFlow();
        EntityPair pair = synced(owningFlow);
        DeferredOperation waiting = operationFor(pair, "a value the other flow produces");

        // The observing flow's job notices the dependency. It holds the wrong
        // flow's lock, so all it may do is record the fact.
        lifecycle.dependencyAvailable(dsl(), waiting.id());
        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state())
                .as("no job of another flow writes this pair, however promptly it observed the"
                        + " dependency (D34)")
                .isEqualTo(PairState.DEFERRED);
        assertThat(lifecycle.resumeReadyPairs(dsl(), observingFlow)).isEmpty();

        // The owning flow's next tick applies it.
        assertThat(lifecycle.resumeReadyPairs(dsl(), owningFlow))
                .extracting(EntityPair::id)
                .containsExactly(pair.id());
    }

    private EntityPair pending(UUID flowId) {
        return lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, "task", UUID.randomUUID().toString(), null));
    }

    private EntityPair synced(UUID flowId) {
        EntityPair pair = pending(flowId);
        return lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
    }

    /** Defers {@code pair} on a dependency and returns the operation recorded. */
    private DeferredOperation operationFor(EntityPair pair, String dependency) {
        lifecycle.defer(dsl(), pair.id(), dependency);
        return operations.unresolvedFor(dsl(), pair.id()).stream()
                .filter(operation -> operation.dependency().equals(dependency))
                .findFirst()
                .orElseThrow();
    }
}
