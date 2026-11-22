package org.tasksyncronizer.core.pairinspection;

import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.links.LinkOrigin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Что паре <b>причитается</b> по связям (INSP-5, LINK-24) — одна незакрытая
 * строка носителя.
 *
 * <p>Это <em>не</em> связи пары: те лежат в снапшоте (`CANON-10`) и показаны
 * отдельно и другими словами. Здесь — набор, который ещё не записан на
 * противоположной стороне, в идентификаторах стороны-источника, и то, что его
 * туда положило: загрузка, не давшая создаваемой записи её связей (D29), или
 * перенос изменения связи на уже спаренную запись (LINK-20).
 *
 * <p>Оговорка «связи в том виде, в каком их прочла загрузка» снята вместе с
 * причиной, по которой стояла: до `CANON-10` связей пары не существовало, и
 * показывать было нечего, кроме памяти загрузки.
 *
 * <p><b>Момента записи здесь нет, и это не упущение.</b> Выборка отбирает
 * строки условием {@code attached_at is null} — «причитается» и значит «ещё не
 * записано», — поэтому колонка пуста по построению, а выведенный из неё
 * предикат {@code attached()} не мог вернуть true ни на одной карточке. Пустое
 * поле и предикат, всегда отвечающий «нет», читаются как факт о паре, а не как
 * следствие условия выборки. Записанные связи показывает снапшот
 * (`CANON-10`), и другими словами.
 */
public record CardLinks(
        SideLabel sourceSide,
        LinkOrigin origin,
        Map<String, List<String>> owed) {

    public CardLinks {
        Objects.requireNonNull(sourceSide, "sourceSide");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(owed, "owed");
        Map<String, List<String>> ordered = new LinkedHashMap<>();
        owed.forEach((field, targets) -> ordered.put(field, List.copyOf(targets)));
        owed = java.util.Collections.unmodifiableMap(ordered);
    }
}
