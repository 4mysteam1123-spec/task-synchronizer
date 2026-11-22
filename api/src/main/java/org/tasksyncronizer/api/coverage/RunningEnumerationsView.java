package org.tasksyncronizer.api.coverage;

import org.tasksyncronizer.core.flowadmin.RunningCoveragePass;

import java.time.Instant;
import java.util.List;

/**
 * Что держит документ этого потока прямо сейчас (UI-23.1, FAPI-3.5).
 *
 * <p>Читается оболочкой при открытии потока, потому что причина отключённой
 * кнопки «Сохранить» обязана быть названа <b>до</b> нажатия, а не прийти
 * отказом после. Вывести её в браузере нечем: идущий проход мог быть начат с
 * другой вкладки или другим человеком.
 *
 * <p>Тот же ответ, который получает путь сохранения, и получен он тем же
 * портом: два источника «что держит документ» разошлись бы молча, и экран
 * предлагал бы сохранение, которое поверхность отклоняет.
 *
 * @param nextPageReadsAtMost во что обойдётся следующая страница — названо
 *                            прежде, чем потрачено (COV-2, DRY-8)
 */
public record RunningEnumerationsView(
        List<RunningEnumerationView> running, int nextPageReadsAtMost) {

    public record RunningEnumerationView(String selection, String side, Instant startedAt) {
    }

    public static RunningEnumerationsView of(List<RunningCoveragePass> running, int pageBudget) {
        return new RunningEnumerationsView(
                running.stream()
                        .map(pass -> new RunningEnumerationView(
                                pass.selection(), pass.side().name(), pass.startedAt()))
                        .toList(),
                pageBudget);
    }
}
