package org.tasksyncronizer.api.coverage;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.coverage.CoverageCaveat;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Оговорка отчёта покрытия, как её отдаёт поверхность: текстом, который
 * оболочка печатает как есть (COV-17), — и потому уже со стороной, если
 * оговорка её называет (COV-20).
 */
class CoverageCaveatViewTest {

    @Test
    @DisplayName("COV-20.1: отметка о неопрашиваемой стороне приходит с поверхности, называя сторону")
    void theUnpolledSideCaveatNamesTheSide() {
        CoverageCaveatView view = CoverageCaveatView.of(CoverageCaveat.SIDE_IS_NOT_POLLED, SideLabel.A);

        assertThat(view.code()).isEqualTo("SIDE_IS_NOT_POLLED");
        assertThat(view.text())
                .as("оболочка предложений о платформе не сочиняет (D133), поэтому сторону в"
                        + " текст подставляет поверхность")
                .contains("сторона A")
                .doesNotContain("%s");
    }

    @Test
    @DisplayName("COV-17: четыре постоянные оговорки отдаются как написаны")
    void theFourStandingCaveatsAreHandedOnAsWritten() {
        for (CoverageCaveat caveat : CoverageCaveat.values()) {
            if (caveat == CoverageCaveat.SIDE_IS_NOT_POLLED) {
                continue;
            }
            assertThat(CoverageCaveatView.of(caveat, SideLabel.B).text()).isEqualTo(caveat.text());
        }
    }
}
