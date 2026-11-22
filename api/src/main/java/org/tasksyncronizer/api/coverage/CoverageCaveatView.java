package org.tasksyncronizer.api.coverage;

import org.tasksyncronizer.core.coverage.CoverageCaveat;
import org.tasksyncronizer.core.flowconfig.SideLabel;

/**
 * Одна из оговорок, которыми отчёт обязан сопровождаться: четырёх на каждом
 * отчёте (COV-17) и пятой на отчёте по стороне, которую поток не опрашивает
 * (COV-20).
 *
 * <p>Текст приходит с поверхности, а не сочиняется оболочкой: оболочка
 * собственных суждений о платформе не выносит (D133, D135, UI-5), и четыре
 * предложения, написанные в браузере, были бы ровно таким суждением — да ещё и
 * расходящимся с ядром при первой же правке.
 *
 * @param code машиночитаемое имя оговорки: по нему вкладка вправе выделить
 *             третью, самую дорогую, не разбирая текста
 */
public record CoverageCaveatView(String code, String text) {

    /**
     * @param side сторона единицы, по которой посчитан отчёт: оговорка, которая
     *             сторону называет, получает её в текст здесь, а не в браузере
     */
    public static CoverageCaveatView of(CoverageCaveat caveat, SideLabel side) {
        return new CoverageCaveatView(caveat.name(), caveat.textFor(side));
    }
}
