package org.tasksyncronizer.api.dryrun;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.api.fieldcatalog.FieldCatalogOutcome;
import org.tasksyncronizer.core.dryrun.DryRunReport;
import org.tasksyncronizer.core.dryrun.LinkReport;
import org.tasksyncronizer.core.dryrun.SkipReport;

import java.util.List;

/**
 * Что поверхность отвечает на пробный прогон (FAPI-16, DRY-4 — DRY-8).
 *
 * <p>Три перечня полей, а не один: три ступени отвечают на разные вопросы, и
 * поле, присутствующее на одной, законно отсутствует на другой. {@code canon} —
 * запись, приведённая к каноническим значениям через {@code read} стороны, с
 * которой она взята; {@code create} — черновик, который понёс бы {@code create},
 * без {@code crossFlowLookup} (D118) и без связей вовсе (D29); {@code update} —
 * патч, который понёс бы {@code update}. Разница не косметическая: политика
 * {@code onUnmapped: incident} выбрасывает поле из создаваемой записи, и
 * обязательное при создании поле означает, что записи не будет, — видно это
 * только на черновике.
 *
 * <p><b>Никуда ничего не записано</b> (DRY-1). Всё, что перенос поднял бы
 * инцидентами, лежит в этих перечнях.
 *
 * @param attachmentsTravelSeparately сказано один раз на ответ, а не на каждое
 *                            поле: поля `kind: attachmentRef` в черновик
 *                            создания и в патч обновления не входят **по
 *                            построению** (`APL-12`) и едут своим каналом.
 *                            Без этой пометки исправный маппинг вложений
 *                            читается как сломанный — аналитик видит в патче
 *                            все поля, кроме объявленного им, и идёт править
 *                            то, что работает. Это утверждение о механизме, а
 *                            не вердикт о документе (D133): в тексте ничего не
 *                            помечается
 * @param createdFromRevision ревизия, по которой посчитан черновик создания,
 *                            когда источник хранит историю: перенос строит
 *                            черновик по <em>первой</em> ревизии и проигрывает
 *                            остальные поверх, так что черновик по текущему
 *                            состоянию был бы патчем, которого не будет
 * @param wouldBeWritten      false, когда правило пропуска подавило запись:
 *                            патч всё равно посчитан и показан (DRY-6)
 * @param sourceUnpolled      сторона, с которой прочитана запись, объявлена в
 *                            представленном документе {@code polled: false}
 *                            (DRY-16): поток из неё сегодня не переносит
 *                            ничего, и показанное поедет после возврата опроса.
 *                            Сказано один раз на ответ; результат посчитан
 *                            полностью, в тексте ничего не помечается (D133)
 */
public record DryRunView(
        String selection,
        String side,
        String direction,
        JsonNode record,
        List<FieldView> canon,
        List<FieldView> create,
        List<FieldView> update,
        boolean wouldBeWritten,
        List<SkipRuleView> skipRules,
        List<LinkView> links,
        String revisions,
        int revisionCount,
        String createdFromRevision,
        boolean attachmentsTravelSeparately,
        boolean sourceUnpolled) {

    /**
     * @param source  каталог системы, с которой запись прочитана
     * @param target  каталог системы, в которую она бы уехала
     */
    public static DryRunView of(
            DryRunReport report, FieldCatalogOutcome source, FieldCatalogOutcome target) {

        return new DryRunView(
                report.selection(),
                report.side().name(),
                report.direction().name(),
                report.nativeRecord(),
                FieldView.of(report.canon(), source),
                FieldView.of(report.create(), target),
                FieldView.of(report.update(), target),
                !report.skip().suppressed(),
                report.skip().rules().stream().map(SkipRuleView::of).toList(),
                report.links().stream().map(LinkView::of).toList(),
                report.revisions().availability().name(),
                report.revisions().count(),
                report.createdFromRevision(),
                report.attachmentsTravelSeparately(),
                report.sourceUnpolled());
    }

    /**
     * Вердикт одного правила пропуска, названного номером в {@code skipRules}:
     * имени у правила в документе нет, и завести имя значило бы править схему
     * секции, принадлежащей другой способности (DRY-6).
     */
    public record SkipRuleView(int rule, String verdict, String detail, String pointer) {

        static SkipRuleView of(SkipReport.RuleReport report) {
            return new SkipRuleView(
                    report.rule(), report.verdict().name(), report.detail(), report.pointer());
        }
    }

    /**
     * Одна цель одной связи. Ожидание — исход, а не ошибка: у потока, который
     * не запускали, пар нет вовсе, и подан ошибкой этот раздел научит оператора
     * его не читать (DRY-7).
     */
    public record LinkView(
            String canonField,
            String target,
            String status,
            String counterpart,
            List<String> selections) {

        static LinkView of(LinkReport report) {
            return new LinkView(report.canonField(), report.target(), report.status().name(),
                    report.counterpart(), report.selections());
        }
    }
}
