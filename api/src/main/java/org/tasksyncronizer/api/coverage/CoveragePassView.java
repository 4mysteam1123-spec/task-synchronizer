package org.tasksyncronizer.api.coverage;

import org.tasksyncronizer.core.coverage.CoveragePass;

import java.time.Instant;

/**
 * Где стоит перечисление после того, как его начали или пролистали на страницу
 * (COV-2, COV-4).
 *
 * <p>Числа два, и второго нет намеренно: сколько записей перечислено — есть,
 * сколько их всего — нет. {@code Page<T>} общего числа не несёт ни у одного
 * коннектора, и завести его ради строки прогресса значило бы расширять контракт
 * D8 флагом, читать который сегодня некому (COV-4).
 *
 * @param recordsUnmappable    сколько записей не удалось провести через маппинг
 *                            потока вообще (COV-19): страницу это не
 *                            останавливает, но в накопление такая запись не
 *                            даёт ничего, и число названо там же, где число
 *                            отсеянных
 * @param nextPageReadsAtMost во что обойдётся следующая страница, прежде чем
 *                            она потрачена — по образцу ленты ревизий (DRY-8).
 *                            Бюджет развёртывания, а не параметр запроса
 *                            (COV-16)
 */
public record CoveragePassView(
        String selection,
        String side,
        long configVersion,
        Instant startedAt,
        boolean enumerationComplete,
        long recordsEnumerated,
        long recordsSkipped,
        long recordsUnmappable,
        int nextPageReadsAtMost) {

    public static CoveragePassView of(CoveragePass pass, int pageBudget) {
        return new CoveragePassView(
                pass.unit().selection(),
                pass.unit().side().name(),
                pass.configVersion(),
                pass.startedAt(),
                pass.enumerationComplete(),
                pass.recordsEnumerated(),
                pass.recordsSkipped(),
                pass.recordsUnmappable(),
                pageBudget);
    }
}
