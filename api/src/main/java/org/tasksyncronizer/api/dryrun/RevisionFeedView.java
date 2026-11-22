package org.tasksyncronizer.api.dryrun;

import org.tasksyncronizer.api.fieldcatalog.FieldCatalogOutcome;
import org.tasksyncronizer.core.dryrun.RevisionFeed;
import org.tasksyncronizer.core.dryrun.RevisionFeedPlan;
import org.tasksyncronizer.core.dryrun.RevisionPatchReport;

import java.util.List;

/**
 * Лента патчей по истории записи, страницей (DRY-8, DRY-9, DRY-10).
 *
 * @param nextAnchor          ревизия, по которой запрашивается следующая
 *                            страница, или {@code null}, когда история
 *                            исчерпана: якорь там пригласил бы ещё одну пустую
 *                            страницу и ещё одно обращение
 * @param emptyPatches        сколько ревизий не меняют ничего из того, что
 *                            несёт маппинг. Показывается, а не прячется:
 *                            сплошные пустые патчи — известная сигнатура
 *                            источника, отдающего текущее состояние на любой
 *                            запрошенный номер версии, и реплей на таком
 *                            источнике отчитывается о завершённой миграции, не
 *                            перенеся ничего
 * @param linksAreAttachedSeparately сказано один раз на всю ленту, а не на
 *                            каждом патче: связи не входят ни в один патч
 *                            реплея по построению (D29), и без этой фразы
 *                            исправный маппинг связей читается как сломанный
 * @param failedAtRevision    ревизия, на которой чтение отказало, или
 *                            {@code null}; посчитанное до неё сохранено
 */
public record RevisionFeedView(
        int totalRevisions,
        List<RevisionPatchView> patches,
        int emptyPatches,
        String nextAnchor,
        boolean linksAreAttachedSeparately,
        String failedAtRevision,
        String failureDetail) {

    public static RevisionFeedView of(RevisionFeed feed, FieldCatalogOutcome target) {
        return new RevisionFeedView(
                feed.totalRevisions(),
                feed.patches().stream().map(patch -> RevisionPatchView.of(patch, target)).toList(),
                feed.emptyPatches(),
                feed.nextAnchor(),
                feed.linksAreAttachedSeparately(),
                feed.failedAtRevision(),
                feed.failureDetail());
    }

    /**
     * @param batchBoundary где очередной пакет реплея остановился бы, отдав
     *                      advisory lock потока (D34)
     */
    public record RevisionPatchView(
            String revision,
            String changedAt,
            List<FieldView> fields,
            boolean empty,
            boolean batchBoundary) {

        static RevisionPatchView of(RevisionPatchReport report, FieldCatalogOutcome target) {
            return new RevisionPatchView(
                    report.revision(),
                    report.changedAt().toString(),
                    FieldView.of(report.fields(), target),
                    report.empty(),
                    report.batchBoundary());
        }
    }

    /**
     * Во что обойдётся лента, до того как её начали считать (DRY-9.2).
     *
     * @param reads сколько обращений к внешней системе потребует вся история,
     *              вместе с уже сделанным перечислением. Число, на которое
     *              оператор соглашается, а не узнаёт постфактум
     */
    public record RevisionFeedPlanView(String availability, int revisions, int reads) {

        public static RevisionFeedPlanView of(RevisionFeedPlan plan) {
            return new RevisionFeedPlanView(
                    plan.availability().name(), plan.revisions(), plan.reads());
        }
    }
}
