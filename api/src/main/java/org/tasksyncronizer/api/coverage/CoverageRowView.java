package org.tasksyncronizer.api.coverage;

import org.tasksyncronizer.core.coverage.CoverageRow;

/**
 * Одна строка накопленного: встреченное значение, отсутствие или место
 * документа (COV-5, COV-7, COV-9).
 *
 * <p>Один вид на три формы, потому что три вида были бы тремя местами, где
 * добавленное поле надо не забыть, — а читает их одна и та же вкладка. Форма
 * названа полем, а не выведена из того, какие поля пусты.
 *
 * @param pointer            указатель JSON Pointer в документ, против которого
 *                           считалось покрытие. Оболочка переводит по нему в
 *                           редакторе и <b>не ставит пометки</b>: непокрытое
 *                           значение нарушением не является (UI-23.2)
 * @param exampleExternalId  одна запись, на которой встретилось (COV-8)
 */
public record CoverageRowView(
        String form,
        String side,
        String canonField,
        boolean reversed,
        String detail,
        String nativeValue,
        String pointer,
        long records,
        String exampleExternalId) {

    public static CoverageRowView of(CoverageRow row) {
        return new CoverageRowView(
                row.form().name(),
                row.side().name(),
                row.canonField(),
                row.reversed(),
                row.detail(),
                row.nativeValue(),
                row.pointer(),
                row.records(),
                row.exampleExternalId());
    }
}
