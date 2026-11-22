package org.tasksyncronizer.core.pairinspection;

import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.PairState;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Одна найденная пара (INSP-2).
 *
 * <p><b>Одна строка на пару, а не на совпадение.</b> Идентификатор, совпавший и
 * с {@code external_id_a}, и с {@code external_id_b} одной пары, — это по-прежнему
 * одна пара; поданный двумя строками, он читается как две записи, которых нет.
 *
 * @param matchedSides стороны, на которых идентификатор совпал с номером,
 *                     который пара называет сейчас: одна, а в редком случае обе
 *                     — в порядке {@code A}, {@code B}; пусто, когда пара найдена
 *                     только по прежнему номеру
 * @param formerlyMatchedSides стороны, на которых идентификатор — прежний номер
 *                     записи, пересозданной восстановлением (INSP-17): поиск
 *                     обязан сказать, что найдено по номеру, которого у записи
 *                     больше нет, а не выдать его за текущий
 * @param state        состояние пары из семи (D12): оно и есть первое, ради
 *                     чего оператор пришёл
 */
public record PairMatch(
        UUID pairId,
        UUID flowId,
        String selection,
        List<SideLabel> matchedSides,
        List<SideLabel> formerlyMatchedSides,
        String externalIdA,
        String externalIdB,
        PairState state) {

    public PairMatch {
        Objects.requireNonNull(pairId, "pairId");
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(state, "state");
        matchedSides = List.copyOf(Objects.requireNonNull(matchedSides, "matchedSides"));
        formerlyMatchedSides = List.copyOf(Objects.requireNonNull(formerlyMatchedSides, "formerlyMatchedSides"));
        if (matchedSides.isEmpty() && formerlyMatchedSides.isEmpty()) {
            throw new IllegalArgumentException(
                    "a match that names no side is not a match: the side is what says which"
                            + " system's number this was");
        }
    }
}
