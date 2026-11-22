package org.tasksyncronizer.core.flowadmin;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.Objects;

/**
 * Одно идущее перечисление покрытия, каким его называет отказ пути сохранения
 * (FAPI-3.5).
 *
 * <p>Названо тремя вещами, и ни одна не лишняя: <b>какую выборку и сторону</b>
 * перечисляют — чтобы человек знал, какое из своих действий отменяет, — и
 * <b>когда начато</b>, потому что перечисление снимается ещё и по сроку от
 * последней страницы, и «идёт двадцать минут» и «идёт двадцать секунд» ведут к
 * разным решениям.
 *
 * <p>Собственный тип, а не тип способности покрытия: путь сохранения знает о
 * ней ровно то, что нужно отказу, и не больше — по той же причине, по которой
 * {@code ActiveFlows} отдаёт идентификаторы, а не строки таблицы потоков.
 */
public record RunningCoveragePass(String selection, SideLabel side, Instant startedAt) {

    public RunningCoveragePass {
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(startedAt, "startedAt");
    }
}
