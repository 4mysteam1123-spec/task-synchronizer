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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * APL-13.5 against APL-11: a link change nothing carries, for two different
 * reasons that must not be told the same way.
 *
 * <p>Pinned at the verdict rather than through a tick, because what tells the
 * two apart is exactly what the verdict hands on — {@code uncarriable} is the
 * one thing the APL-11 report is written from, and nothing else of it leaves
 * the process but a log line.
 */
class LinkComparisonTest {

    private static final String PARENT = "parent";
    private static final UUID TARGET = UUID.randomUUID();

    /** The baseline: written, and holding no parent. */
    private static final EntityPairSnapshot SNAPSHOT = new EntityPairSnapshot(
            UUID.randomUUID(), Map.of(), Map.of(), SnapshotLinks.of(Map.of(PARENT, Set.of())), 1);

    @Test
    @DisplayName("APL-13.5: связь, изменившаяся на неопрашиваемой стороне, не заводит носителя и не сообщается как APL-11")
    void aLinkChangeOnAnUnpolledSideIsNeitherCarriedNorReportedAsUncarriable() {
        LinkChangeVerdict verdict = aParentSetOnSideA(
                source -> source == SideLabel.B,
                (receiving, field) -> false);

        assertThat(verdict.carriesNothing())
                .as("строка носителя по закрытому направлению не заводится")
                .isTrue();
        assertThat(verdict.movesTheBaseline())
                .as("часть связей снапшота по этому полю не двигается — изменение числится"
                        + " непереносённым и едет, когда направление откроют")
                .isFalse();
        assertThat(verdict.uncarriable())
                .as("APL-11 — о направлении, которое документ оставил открытым и которому нечем"
                        + " нести; это направление документ закрыл намеренно")
                .isEmpty();
    }

    @Test
    @DisplayName("APL-13.5: закрытое направление не перебивает приёмник, который поле пишет")
    void aClosedDirectionCarriesNothingEvenWhereTheReceiverWritesTheField() {
        LinkChangeVerdict verdict = aParentSetOnSideA(
                source -> source == SideLabel.B,
                (receiving, field) -> true);

        assertThat(verdict.carriesNothing()).isTrue();
        assertThat(verdict.movesTheBaseline()).isFalse();
        assertThat(verdict.uncarriable()).isEmpty();
    }

    @Test
    @DisplayName("APL-11.1: при открытом направлении без записи поля изменение по-прежнему называется неперевозимым")
    void anOpenDirectionWhoseReceiverDoesNotWriteTheFieldIsStillReported() {
        LinkChangeVerdict verdict = aParentSetOnSideA(
                source -> true,
                (receiving, field) -> false);

        assertThat(verdict.uncarriable()).containsExactly(PARENT);
        assertThat(verdict.carriesNothing()).isTrue();
    }

    /** Side A now names a parent the baseline did not hold; side B is where the baseline left it. */
    private static LinkChangeVerdict aParentSetOnSideA(
            java.util.function.Predicate<SideLabel> openFrom,
            java.util.function.BiPredicate<SideLabel, String> writes) {

        SideLinks a = SideLinks.of(SideLabel.A, Map.of(PARENT, List.of(TARGET)), Set.of(PARENT), Set.of());
        SideLinks b = SideLinks.of(SideLabel.B, Map.of(), Set.of(PARENT), Set.of());
        return LinkComparison.of(SNAPSHOT, a, b,
                Map.of(SideLabel.A, true, SideLabel.B, true),
                Map.of(SideLabel.A, Map.of(PARENT, List.of("OWN-8")), SideLabel.B, Map.of()),
                Set.of(PARENT), Set.of(), openFrom, writes);
    }
}
