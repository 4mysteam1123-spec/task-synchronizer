package org.tasksyncronizer.api;

import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.flowadmin.FlowSummary;
import org.tasksyncronizer.core.orchestration.FlowJobKind;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Поток на проводе (FAPI-5): что попросил оператор и что происходит на самом
 * деле, рядом.
 *
 * <p>{@code desiredState} при пустом {@code schedule} — и есть наблюдаемый
 * признак потока, активированного не полностью. Он здесь виден, а не скрыт: это
 * единственное, что отличает такой поток от остановленного намеренно.
 *
 * <p>{@code name} — отображаемое имя, заданное человеком, либо {@code null}
 * (FAPI-17). Производного из документа ярлыка здесь нет и не будет: ярлык
 * вычисляется при показе и не хранится нигде (UI-22), а поверхность, отдающая
 * его наравне с именем, — это первое место, где он был бы сохранён.
 */
public record FlowView(
        UUID flowId,
        String name,
        FlowState desiredState,
        boolean configured,
        long configVersion,
        List<ScheduledJobView> schedule) {

    static FlowView of(FlowSummary summary) {
        return new FlowView(
                summary.flowId(),
                summary.name(),
                summary.desiredState(),
                summary.configured(),
                summary.configVersion(),
                summary.schedule().stream()
                        .map(job -> new ScheduledJobView(job.kind(), job.nextExecution(),
                                job.failuresInARow(), job.lastFailureAt()))
                        .toList());
    }

    /**
     * Задание, которое действительно стоит в расписании, время его следующего
     * запуска и сколько раз подряд оно падало (#90).
     */
    public record ScheduledJobView(
            FlowJobKind kind, Instant nextExecution, int failuresInARow, Instant lastFailureAt) {
    }
}
