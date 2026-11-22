package org.tasksyncronizer.api.dryrun;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.api.fieldcatalog.FieldCatalogOutcome;
import org.tasksyncronizer.core.dryrun.FieldReport;

import java.util.List;

/**
 * Одно каноническое поле на одной ступени прогона: что вышло, чем и откуда
 * (DRY-4).
 *
 * <p>Нативных <em>входных</em> значений здесь нет: запись возвращается целиком и
 * ровно такой, какой её отдала система (DRY-13), а нативные поля этой записи
 * названы — так что копия входов была бы вторым, неполным экземпляром того, что
 * у читателя уже есть.
 *
 * @param status  {@code VALUE}, {@code ABSENT}, {@code INCIDENT}, {@code
 *                DEFERRED} — или одна из трёх причин, по которым поле не
 *                вычислялось вовсе. Последние три не «отсутствие»: прочитанные
 *                как отсутствие, они читаются как маппинг, который ничего не
 *                даёт, и аналитик идёт искать дефект в исправном документе
 * @param pointer место записи маппинга в <em>присланном</em> документе, или
 *                {@code null}. Переход, а не пометка: вердикт о документе
 *                выносит только сохранение (D133)
 * @param marks   пометки нативных имён по каталогу полей — пометки, а не
 *                вердикт (D134); на исход прогона не влияют
 */
public record FieldView(
        String canonField,
        String kind,
        List<String> nativeFields,
        JsonNode value,
        String status,
        String detail,
        String pointer,
        List<ResolutionView> provenance,
        List<NativeFieldMark> marks) {

    static FieldView of(FieldReport report, FieldCatalogOutcome catalog) {
        return new FieldView(
                report.canonField(),
                report.kind().name(),
                report.nativeFields(),
                report.value(),
                report.status().name(),
                report.detail(),
                report.pointer(),
                report.provenance().stream().map(ResolutionView::of).toList(),
                report.nativeFields().stream()
                        .map(nativeField -> NativeFieldMark.of(nativeField, catalog))
                        .toList());
    }

    static List<FieldView> of(List<FieldReport> reports, FieldCatalogOutcome catalog) {
        return reports.stream().map(report -> of(report, catalog)).toList();
    }
}
