package org.tasksyncronizer.api.coverage;

import org.tasksyncronizer.core.coverage.CoverageReport;

import java.time.Instant;
import java.util.List;

/**
 * Отчёт о покрытии выборки, каким его получает вкладка (COV-1, COV-4, COV-14,
 * COV-17).
 *
 * <p><b>Асимметрия двух утверждений выражена полем, а не выводима из пустого
 * списка.</b> Пустой {@code uncoveredValues} на незавершённом перечислении
 * значит «пока ничего не встретилось», и прочитанный как «непокрытого нет» он
 * соврал бы самым дорогим образом. Поэтому «непокрытого не найдено» приходит
 * отдельным ответом ядра, а не вычисляется в браузере (COV-4, UI-24).
 *
 * <p>Поля «сколько всего записей в выборке» здесь нет и быть не может: контракт
 * коннектора общего числа не несёт.
 *
 * @param fieldsSubstitutingADefault поля, объявившие подстановку значения по
 *                                   умолчанию: у работающего потока такое поле
 *                                   не поднимает <b>ничего</b>, и покрытие по
 *                                   нему не видно ниоткуда (COV-18.2)
 * @param recordsUnmappable          сколько записей не удалось провести через
 *                                   маппинг потока вообще (COV-19): они не дали
 *                                   в накопление ничего, и умолчать о них
 *                                   значило бы предъявить «непокрытого нет» про
 *                                   записи, которых никто не прочитал
 * @param valuesAccumulated          сколько различных значений накоплено всего
 * @param valuesRead                 сколько из них несёт этот ответ — самые
 *                                   частые. Отчёт о большой выборке иначе
 *                                   вычитывается целиком в одно тело ответа, а
 *                                   выборка, на которой их становится
 *                                   несчётно, — ровно та, ради которой отчёт и
 *                                   спрашивают
 */
public record CoverageReportView(
        String selection,
        String side,
        long configVersion,
        Instant enumeratedAt,
        Instant completedAt,
        boolean enumerationComplete,
        boolean noUncoveredValuesFound,
        long recordsEnumerated,
        long recordsSkipped,
        long recordsUnmappable,
        int valuesAccumulated,
        int valuesRead,
        List<CoverageRowView> uncoveredValues,
        List<CoverageRowView> absences,
        List<CoverageRowView> documentSites,
        List<String> fieldsSubstitutingADefault,
        List<CoverageCaveatView> caveats) {

    public static CoverageReportView of(CoverageReport report) {
        return new CoverageReportView(
                report.unit().selection(),
                report.unit().side().name(),
                report.configVersion(),
                report.enumeratedAt(),
                report.completedAt().orElse(null),
                report.enumerationComplete(),
                report.noUncoveredValuesFound(),
                report.recordsEnumerated(),
                report.recordsSkipped(),
                report.recordsUnmappable(),
                report.valuesAccumulated(),
                report.valuesRead(),
                report.uncoveredValues().stream().map(CoverageRowView::of).toList(),
                report.absences().stream().map(CoverageRowView::of).toList(),
                report.documentSites().stream().map(CoverageRowView::of).toList(),
                report.fieldsSubstitutingADefault(),
                report.caveats().stream()
                        .map(caveat -> CoverageCaveatView.of(caveat, report.unit().side()))
                        .toList());
    }
}
