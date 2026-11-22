package org.tasksyncronizer.core.changeapplication;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.SnapshotLinks;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the comparison makes of a link set both sides edited (LINK-15, LINK-17,
 * LINK-20.6), pinned at the verdict.
 *
 * <p>The merge is two one-sided deltas and no path of its own, so everything it
 * decides is in what the verdict hands on: which side's delta travels first
 * ({@code source}, {@code carry}), what both sides already agree on and the
 * baseline catches up to without a write ({@code settled}), and what goes to
 * the master rule instead ({@code contested}) or is presented for want of a
 * baseline ({@code unbaselined}).
 */
class LinkMergeVerdictTest {

    private static final String BLOCKS = "blocks";
    private static final UUID X = UUID.randomUUID();
    private static final UUID Y = UUID.randomUUID();
    private static final UUID C = UUID.randomUUID();
    private static final UUID D = UUID.randomUUID();
    private static final UUID P = UUID.randomUUID();
    private static final UUID Q = UUID.randomUUID();

    private static final Predicate<SideLabel> BOTH_OPEN = side -> true;
    private static final BiPredicate<SideLabel, String> BOTH_WRITE = (side, field) -> true;

    @Test
    @DisplayName("LINK-15.1/LINK-16: независимые добавления — не спор, первой едет дельта A")
    void independentAdditionsCarryOneSidesDeltaAndContestNothing() {
        LinkChangeVerdict verdict = merged(Set.of(X),
                Set.of(X, P), List.of("A-X", "A-P"), Set.of(),
                Set.of(X, Q), List.of("B-X", "B-Q"), Set.of(),
                BOTH_OPEN);

        assertThat(verdict.contested()).isEmpty();
        assertThat(verdict.unbaselined()).isEmpty();
        assertThat(verdict.source())
                .as("both deltas resolve whole, so the tie goes to side A")
                .isEqualTo(SideLabel.A);
        assertThat(verdict.carry()).containsEntry(BLOCKS, List.of("A-X", "A-P"));
        assertThat(verdict.settled())
                .as("nothing was moved by both sides alike, so the baseline has nothing to catch up")
                .isEmpty();
    }

    @Test
    @DisplayName("LINK-15.2: снятое одной стороной едет рядом с добавленным другой")
    void aRemovalOnOneSideIsCarriedAlthoughTheOtherSideAdded() {
        LinkChangeVerdict verdict = merged(Set.of(X, Y),
                Set.of(Y), List.of("A-Y"), Set.of(),
                Set.of(X, Y, P), List.of("B-X", "B-Y", "B-P"), Set.of(),
                BOTH_OPEN);

        assertThat(verdict.contested()).isEmpty();
        assertThat(verdict.source()).isEqualTo(SideLabel.A);
        assertThat(verdict.carry())
                .as("A's set against the baseline is exactly the removal of X; the pass takes it off B")
                .containsEntry(BLOCKS, List.of("A-Y"));
    }

    @Test
    @DisplayName("LINK-15.3: цель, добавленная обеими, попадает в базу без записи")
    void aTargetBothSidesAddedJoinsTheBaselineAndIsLeftOutOfTheCarriedDelta() {
        LinkChangeVerdict verdict = merged(Set.of(),
                Set.of(C, D), List.of("A-C", "A-D"), Set.of(),
                Set.of(C), List.of("B-C"), Set.of(),
                BOTH_OPEN);

        assertThat(verdict.settled())
                .as("the sides agree on C, so the baseline catches it up at once — carried, it would"
                        + " repeat an existing link, which «Сфера» refuses with the whole patch")
                .containsEntry(BLOCKS, Set.of(C));
        assertThat(verdict.source()).isEqualTo(SideLabel.A);
        assertThat(verdict.carry()).containsKey(BLOCKS);
        assertThat(verdict.contested()).isEmpty();
    }

    @Test
    @DisplayName("LINK-15.4: при закрытом направлении из A едет дельта B")
    void aClosedDirectionLeavesItsDeltaOutstandingAndCarriesTheOpenOne() {
        LinkChangeVerdict verdict = merged(Set.of(X),
                Set.of(X, P), List.of("A-X", "A-P"), Set.of(),
                Set.of(X, Q), List.of("B-X", "B-Q"), Set.of(),
                side -> side == SideLabel.B);

        assertThat(verdict.source()).isEqualTo(SideLabel.B);
        assertThat(verdict.carry()).containsEntry(BLOCKS, List.of("B-X", "B-Q"));
        assertThat(verdict.contested())
                .as("there is no divergence under an elementwise merge, only two one-sided deltas —"
                        + " so APL-5.4 has nothing to present")
                .isEmpty();
        assertThat(verdict.uncarriable())
                .as("a closed direction is the document's decision, not APL-11's defect")
                .isEmpty();
    }

    @Test
    @DisplayName("LINK-15.5: первой едет дельта, чьи цели разрешаются целиком")
    void theDeltaWhoseTargetsAllResolveTravelsFirst() {
        LinkChangeVerdict verdict = merged(Set.of(X),
                Set.of(X, P), List.of("A-X", "A-P", "A-LATER"), Set.of("A-LATER"),
                Set.of(X, Q), List.of("B-X", "B-Q"), Set.of(),
                BOTH_OPEN);

        assertThat(verdict.source())
                .as("A's delta names a record with no pair yet, so it would defer whole; B's goes"
                        + " first")
                .isEqualTo(SideLabel.B);
        assertThat(verdict.carry()).containsEntry(BLOCKS, List.of("B-X", "B-Q"));
    }

    @Test
    @DisplayName("LINK-15: если откладываются обе дельты, пара ждёт по дельте A")
    void whenNeitherDeltaResolvesSideAWaits() {
        LinkChangeVerdict verdict = merged(Set.of(X),
                Set.of(X, P), List.of("A-X", "A-P", "A-LATER"), Set.of("A-LATER"),
                Set.of(X, Q), List.of("B-X", "B-Q", "B-LATER"), Set.of("B-LATER"),
                BOTH_OPEN);

        assertThat(verdict.source()).isEqualTo(SideLabel.A);
    }

    @Test
    @DisplayName("LINK-17/LINK-14: strict и одиночная связь уходят в правило master")
    void aFieldThatIsNotMergedElementwiseIsContested() {
        LinkChangeVerdict verdict = LinkComparison.of(snapshot(Set.of(X)),
                side(SideLabel.A, Set.of(X, P), Set.of()), side(SideLabel.B, Set.of(X, Q), Set.of()),
                Map.of(SideLabel.A, true, SideLabel.B, true),
                Map.of(SideLabel.A, Map.of(BLOCKS, List.of("A-X", "A-P")),
                        SideLabel.B, Map.of(BLOCKS, List.of("B-X", "B-Q"))),
                Set.of(BLOCKS), Set.of(), BOTH_OPEN, BOTH_WRITE);

        assertThat(verdict.contested()).containsExactly(BLOCKS);
        assertThat(verdict.carriesNothing()).isTrue();
    }

    @Test
    @DisplayName("LINK-20.6: без базы разные наборы — NoLinkBaseline при любой стратегии")
    void withNoBaselineDisagreeingSidesAreUnbaselinedWhateverTheStrategy() {
        LinkChangeVerdict verdict = LinkComparison.of(
                new EntityPairSnapshot(UUID.randomUUID(), Map.of(), Map.of(),
                        SnapshotLinks.notWritten(), 1),
                side(SideLabel.A, Set.of(X), Set.of()), side(SideLabel.B, Set.of(Y), Set.of()),
                Map.of(SideLabel.A, true, SideLabel.B, true),
                Map.of(SideLabel.A, Map.of(BLOCKS, List.of("A-X")),
                        SideLabel.B, Map.of(BLOCKS, List.of("B-Y"))),
                Set.of(BLOCKS), Set.of(BLOCKS), BOTH_OPEN, BOTH_WRITE);

        assertThat(verdict.unbaselined()).containsExactly(BLOCKS);
        assertThat(verdict.contested())
                .as("with no baseline there is nothing for master to compare either")
                .isEmpty();
        assertThat(verdict.movesTheBaseline()).isFalse();
    }

    private static LinkChangeVerdict merged(
            Set<UUID> baseline,
            Set<UUID> onA, List<String> rawA, Set<String> awaitingA,
            Set<UUID> onB, List<String> rawB, Set<String> awaitingB,
            Predicate<SideLabel> openFrom) {

        return LinkComparison.of(snapshot(baseline),
                side(SideLabel.A, onA, awaitingA), side(SideLabel.B, onB, awaitingB),
                Map.of(SideLabel.A, true, SideLabel.B, true),
                Map.of(SideLabel.A, Map.of(BLOCKS, rawA), SideLabel.B, Map.of(BLOCKS, rawB)),
                Set.of(BLOCKS), Set.of(BLOCKS), openFrom, BOTH_WRITE);
    }

    private static EntityPairSnapshot snapshot(Set<UUID> baseline) {
        return new EntityPairSnapshot(UUID.randomUUID(), Map.of(), Map.of(),
                SnapshotLinks.of(Map.of(BLOCKS, baseline)), 1);
    }

    private static SideLinks side(SideLabel label, Set<UUID> targets, Set<String> awaiting) {
        return SideLinks.of(label, Map.of(BLOCKS, List.copyOf(targets)), Set.of(BLOCKS), Set.of(),
                awaiting.isEmpty() ? Map.of() : Map.of(BLOCKS, awaiting));
    }
}
