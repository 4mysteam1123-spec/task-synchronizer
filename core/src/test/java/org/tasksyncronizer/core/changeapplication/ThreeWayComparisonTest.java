package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The truth table of §6.1, less the master arm this capability does not own.
 *
 * <p>Every row of that table is a case here, and "deleted" is
 * {@link ComparedValue#absent()} — a value of the comparison's input domain and
 * not a path of its own (APL-1.2).
 */
class ThreeWayComparisonTest {

    private static final ComparedValue V = ComparedValue.of(TextNode.valueOf("V"));
    private static final ComparedValue V_PRIME = ComparedValue.of(TextNode.valueOf("V'"));
    private static final ComparedValue V_SECOND = ComparedValue.of(TextNode.valueOf("V''"));
    private static final ComparedValue DELETED = ComparedValue.absent();

    @Test
    @DisplayName("APL-2.1: V | V | V — neither side moved, and nothing is owed")
    void neitherSideMoved() {
        assertThat(ThreeWayComparison.compare(V, V, V))
                .isEqualTo(new ThreeWayOutcome.InAgreement());
    }

    @Test
    @DisplayName("APL-1.1/APL-3.1: V | V' | V — A moved alone")
    void onlySideAMoved() {
        assertThat(ThreeWayComparison.compare(V, V_PRIME, V))
                .isEqualTo(new ThreeWayOutcome.ChangedOnOneSide(SideLabel.A));
    }

    @Test
    @DisplayName("APL-3.2: V | V | V' — B moved alone")
    void onlySideBMoved() {
        assertThat(ThreeWayComparison.compare(V, V, V_PRIME))
                .isEqualTo(new ThreeWayOutcome.ChangedOnOneSide(SideLabel.B));
    }

    @Test
    @DisplayName("APL-1.2/APL-3.3: V | V | deleted — absence is what moved, by the same algorithm")
    void deletionOnOneSideIsAOneSidedChange() {
        assertThat(ThreeWayComparison.compare(V, V, DELETED))
                .isEqualTo(new ThreeWayOutcome.ChangedOnOneSide(SideLabel.B));
    }

    @Test
    @DisplayName("APL-5.2: V | V' | deleted — one edited, the other deleted, and neither wins")
    void editAgainstDeletionIsADivergence() {
        assertThat(ThreeWayComparison.compare(V, V_PRIME, DELETED))
                .isEqualTo(new ThreeWayOutcome.Diverged());
    }

    @Test
    @DisplayName("APL-5.2: V | deleted | V' — the same the other way round")
    void deletionAgainstEditIsADivergence() {
        assertThat(ThreeWayComparison.compare(V, DELETED, V_PRIME))
                .isEqualTo(new ThreeWayOutcome.Diverged());
    }

    @Test
    @DisplayName("§6.1 row 6: V | deleted | deleted — both gone, and that is not a conflict")
    void bothDeletedIsNotADivergence() {
        assertThat(ThreeWayComparison.compare(V, DELETED, DELETED))
                .isEqualTo(new ThreeWayOutcome.Converged());
    }

    @Test
    @DisplayName("APL-5.1: V | V' | V'' — both moved, to different values")
    void bothMovedToDifferentValues() {
        assertThat(ThreeWayComparison.compare(V, V_PRIME, V_SECOND))
                .isEqualTo(new ThreeWayOutcome.Diverged());
    }

    @Test
    @DisplayName("Both moved to the same value: nothing to carry, but the snapshot is behind both")
    void bothMovedToTheSameValue() {
        assertThat(ThreeWayComparison.compare(V, V_PRIME, V_PRIME))
                .isEqualTo(new ThreeWayOutcome.Converged());
    }

    @Test
    @DisplayName("A field absent from the snapshot that both sides now carry alike is converged")
    void bothCarryWhatTheSnapshotNeverHad() {
        assertThat(ThreeWayComparison.compare(DELETED, V, V))
                .isEqualTo(new ThreeWayOutcome.Converged());
    }

    @Test
    @DisplayName("Absence is a value of its own, never the hash of JSON null")
    void absenceIsNotTheHashOfNull() {
        assertThat(DELETED)
                .isNotEqualTo(ComparedValue.of(com.fasterxml.jackson.databind.node.NullNode.getInstance()));
    }
}
