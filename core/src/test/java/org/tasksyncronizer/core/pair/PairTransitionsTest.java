package org.tasksyncronizer.core.pair;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.tasksyncronizer.core.pair.PairState.DEFERRED;
import static org.tasksyncronizer.core.pair.PairState.DELETED;
import static org.tasksyncronizer.core.pair.PairState.ERROR;
import static org.tasksyncronizer.core.pair.PairState.NEEDS_ATTENTION;
import static org.tasksyncronizer.core.pair.PairState.PENDING;
import static org.tasksyncronizer.core.pair.PairState.SKIPPED;
import static org.tasksyncronizer.core.pair.PairState.SYNCED;

/**
 * Task 6.1 and 6.10: the transition set of D12 is closed. Every transition the
 * spec lists is accepted; every other ordered pair of states is rejected.
 *
 * <p>The allowed set is written out here by hand rather than read from
 * {@link PairTransitions}: a test that asked the implementation what it allows
 * would agree with any implementation, including one that allows everything.
 */
class PairTransitionsTest {

    /**
     * D12's transitions, transcribed from
     * {@code openspec/specs/entity-pair-lifecycle/spec.md} plus the single
     * extension {@code operator-console} adds (PAIR-24).
     */
    private static final Set<List<PairState>> ALLOWED = new LinkedHashSet<>(List.of(
            List.of(PENDING, SYNCED),
            List.of(PENDING, SKIPPED),
            List.of(PENDING, ERROR),
            List.of(PENDING, DEFERRED),
            List.of(SYNCED, SYNCED),
            List.of(SYNCED, NEEDS_ATTENTION),
            List.of(SYNCED, DEFERRED),
            List.of(SYNCED, DELETED),
            List.of(SYNCED, ERROR),
            List.of(SKIPPED, PENDING),
            List.of(DEFERRED, PENDING),
            List.of(DEFERRED, SYNCED),
            List.of(DEFERRED, ERROR),
            List.of(ERROR, SYNCED),
            // The one extension operator-console needed (PAIR-24): a pair that
            // reached ERROR from PENDING was never created, and only the
            // creation path can finish it. NEEDS_ATTENTION gets no such edge —
            // it is drawn from SYNCED alone, so its pairs have a snapshot.
            List.of(ERROR, PENDING),
            List.of(NEEDS_ATTENTION, SYNCED),
            // The three edges `deletions` adds (DEL-3, PAIR-16). A pair deleted
            // on both sides may be resting in any of the four states, and D12
            // drew DELETED from SYNCED alone only because nothing detected a
            // deletion. Routing such a pair through SYNCED is not the
            // alternative: it would record "the sides agree" about a pair
            // neither side has, and present it to the tick as synchronized for
            // an instant.
            List.of(NEEDS_ATTENTION, DELETED),
            List.of(ERROR, DELETED),
            List.of(DEFERRED, DELETED),
            List.of(DELETED, SYNCED),
            // The rebinding of a restore (PAIR-27, PAIR-18, D152): the pair
            // arrives in PENDING with its snapshot reset. DELETED ->
            // NEEDS_ATTENTION is gone — a pair there has a snapshot, and a retry
            // would return it to SYNCED naming a record that no longer exists.
            List.of(SYNCED, PENDING),
            List.of(DELETED, PENDING)));

    static List<List<PairState>> everyOrderedPair() {
        List<List<PairState>> pairs = new ArrayList<>();
        for (PairState from : PairState.values()) {
            for (PairState to : PairState.values()) {
                pairs.add(List.of(from, to));
            }
        }
        return pairs;
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("everyOrderedPair")
    void onlyTheSpecifiedTransitionsAreAllowed(List<PairState> transition) {
        PairState from = transition.get(0);
        PairState to = transition.get(1);

        assertThat(PairTransitions.isAllowed(from, to))
                .as("%s -> %s", from, to)
                .isEqualTo(ALLOWED.contains(transition));
    }

    @Test
    void theSevenStatesOfD12AreTheWholeEnum() {
        assertThat(PairState.values()).containsExactlyInAnyOrder(
                PENDING, SYNCED, NEEDS_ATTENTION, DEFERRED, DELETED, ERROR, SKIPPED);
    }

    @Test
    void anUndefinedTransitionRaisesRatherThanReportingSuccess() {
        assertThatThrownBy(() -> PairTransitions.requireAllowed(NEEDS_ATTENTION, PENDING))
                .isInstanceOf(IllegalPairTransitionException.class)
                .hasMessageContaining("NEEDS_ATTENTION")
                .hasMessageContaining("PENDING");
    }

    @Test
    void aSuppressedPairGainsNoPathToDeleted() {
        // DEL-3.4: a suppressed pair has no counterpart, so there is nothing to
        // carry and nothing to make a tombstone out of. It stays SKIPPED.
        assertThat(PairTransitions.isAllowed(SKIPPED, DELETED)).isFalse();
    }

    @Test
    void aDefinedTransitionPassesTheGuard() {
        PairTransitions.requireAllowed(SYNCED, NEEDS_ATTENTION);
    }

    @Test
    void theClosedSetOfD12CannotBeReopenedByItsOwnCaller() {
        // Map.copyOf copies the map and not the sets in it: a live EnumSet
        // handed out here would be rewritten by one call, and D12's closed set
        // would stop being closed without anything raising.
        assertThatThrownBy(() -> PairTransitions.targetsFrom(SYNCED).clear())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(PairTransitions.targetsFrom(SYNCED)).contains(NEEDS_ATTENTION);
    }
}
