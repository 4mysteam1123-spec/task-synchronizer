package org.tasksyncronizer.api.pairinspection;

import org.tasksyncronizer.core.conflictconsole.PairComparison;
import org.tasksyncronizer.core.pairinspection.LiveRead;

import java.time.Instant;
import java.util.UUID;

/**
 * Ответ на одно действие «прочитать обе стороны» (INSP-8).
 *
 * @param readAt момент обращения к системам — своя отметка, отдельная от
 *               отметки хранимой половины карточки (INSP-10)
 * @param comparison блок сравнения карточки (OCC-5): исход и вердикт такта по
 *               каждому полю, посчитанные из этих же двух ответов
 */
public record LiveReadView(
        UUID pairId, SideReadView sideA, SideReadView sideB, Instant readAt,
        PairComparison comparison) {

    public static LiveReadView of(LiveRead read) {
        return new LiveReadView(read.pairId(), SideReadView.of(read.sideA()),
                SideReadView.of(read.sideB()), read.readAt(), read.comparison());
    }
}
