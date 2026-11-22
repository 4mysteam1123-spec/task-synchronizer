package org.tasksyncronizer.api.coverage;

import org.tasksyncronizer.core.coverage.StaticCoverage;

import java.util.List;

/**
 * Половина покрытия, выводимая из одного документа, — без единого чтения
 * внешней системы (COV-10).
 *
 * <p>Отдельный путь, а не поле отчёта: действие ценой в ноль чтений и действие
 * ценой в перечисление всей выборки не показываются как одно, иначе никто не
 * знает, какое из двух он сейчас потратит (DRY-15).
 *
 * <p>Нарушением здесь не является ничто. Поле, которое поток не везёт ни в одну
 * сторону, могло быть задумано именно таким — значение, читаемое ради правила
 * пропуска и никуда не переносимое, — и правило, придуманное тут, отвергало бы
 * документ, который путь сохранения принимает (D133).
 */
public record StaticCoverageView(List<SelectionView> selections) {

    public record SelectionView(
            String selection,
            List<String> carriedByNoDirection,
            List<UnwrittenFieldView> notWritten) {
    }

    public record UnwrittenFieldView(String side, String canonField) {
    }

    public static StaticCoverageView of(StaticCoverage coverage) {
        return new StaticCoverageView(coverage.selections().stream()
                .map(selection -> new SelectionView(
                        selection.selection(),
                        selection.carriedByNoDirection(),
                        selection.notWritten().stream()
                                .map(field -> new UnwrittenFieldView(
                                        field.side().name(), field.canonField()))
                                .toList()))
                .toList());
    }
}
