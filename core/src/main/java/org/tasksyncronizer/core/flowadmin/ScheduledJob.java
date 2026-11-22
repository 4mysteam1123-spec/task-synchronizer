package org.tasksyncronizer.core.flowadmin;

import org.tasksyncronizer.core.orchestration.FlowJobKind;

import java.time.Instant;
import java.util.Objects;

/**
 * Задание потока, которое действительно стоит в расписании, и время его
 * следующего выполнения — <b>наблюдаемая</b> половина FAPI-5.
 *
 * <p>Читается у планировщика, а не выводится из желаемого состояния: вывести
 * его означало бы получить два утверждения об одном и потерять единственное
 * различие, ради которого чтение потока и существует, — «оператор попросил» и
 * «действительно стоит» это разные вещи.
 *
 * <p>Вместе со временем — сколько раз подряд задание падало и когда упало
 * последний раз (#90). Такт, падающий каждый интервал, watermark не двигает,
 * как и тихий источник, и другого места, где эти два различимы, нет.
 *
 * @param failuresInARow сколько последних выполнений подряд упало; ноль, как
 *                       только одно прошло
 * @param lastFailureAt  когда выполнение упало последний раз, или
 *                       {@code null}, если не падало никогда; успехом не
 *                       стирается — читать рядом с {@code failuresInARow}
 */
public record ScheduledJob(FlowJobKind kind, Instant nextExecution, int failuresInARow, Instant lastFailureAt) {

    public ScheduledJob {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(nextExecution, "nextExecution");
    }
}
