package org.tasksyncronizer.core.flowadmin;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Поток, каким его читает оператор (FAPI-5): что он попросил, и что происходит
 * на самом деле.
 *
 * @param name          отображаемое имя, заданное человеком, или {@code null},
 *                      если имя не задано (FAPI-17). Пустой строкой не
 *                      бывает: «не задано» — состояние, в котором показывающая
 *                      сторона вправе показать производный из документа ярлык
 *                      (UI-22), и пустая строка дала бы третье состояние,
 *                      неотличимое от него на экране
 * @param desiredState  желаемое состояние — то, что попросил оператор
 * @param configured    есть ли у потока сохранённый документ; {@code false} —
 *                      это отсутствие конфигурации, а не пустой документ
 * @param configVersion версия сохранённого документа; 0 у потока, который
 *                      никогда не настраивали
 * @param schedule      задания, которые действительно стоят в расписании.
 *                      Пустой перечень при желаемом {@code ACTIVE} — и есть
 *                      наблюдаемый признак потока, активированного не
 *                      полностью (FAPI-5.2); он тут виден, а не скрыт
 */
public record FlowSummary(
        UUID flowId,
        String name,
        FlowState desiredState,
        boolean configured,
        long configVersion,
        List<ScheduledJob> schedule) {

    public FlowSummary {
        Objects.requireNonNull(flowId, "flowId");
        if (name != null && name.isBlank()) {
            // Это утверждение о СХЕМЕ, а не проверка входа: строку с таким
            // именем не принимает ограничение flow_name_is_not_blank, и
            // принимать не должно — оно объявлено строго строже isBlank()
            // именно потому, что сюда попадает и то, что записали мимо
            // поверхности. Бросок отсюда валит весь перечень потоков разом,
            // так что ослабление ограничения ломает не эту запись, а GET
            // /api/admin/flows целиком.
            throw new IllegalArgumentException(
                    "A blank name is not a name: flow " + flowId + " is either named or unnamed");
        }
        Objects.requireNonNull(desiredState, "desiredState");
        schedule = List.copyOf(Objects.requireNonNull(schedule, "schedule"));
    }
}
