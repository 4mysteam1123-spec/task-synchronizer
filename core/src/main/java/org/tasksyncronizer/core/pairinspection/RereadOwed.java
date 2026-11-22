package org.tasksyncronizer.core.pairinspection;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.Objects;

/**
 * Одна сторона пары, задолжавшая перечитывание, и с какого момента (INSP-16,
 * PAIR-26).
 *
 * <p>Хранимое, а не производное: карточка показывает колонку пары и не
 * вычисляет, когда до пары дойдёт очередь, — очередь зависит от долгов всего
 * потока и от бюджета такта, и любое «через N тактов» было бы обещанием, которое
 * карточка выполнить не может.
 *
 * <p>Вторая половина стоит рядом по той же причине, что у переоценки подавленной
 * пары (INSP-6.2): <b>у остановленного потока тактов нет</b>, и без неё
 * оператор видит «будет перечитана» и ждёт вечно.
 *
 * @param side          сторона, чья запись задолжала прохождение
 * @param since         момент, с которого стоит долг
 * @param flowIsRunning запущен ли поток — есть ли такт, которому перечитывать
 */
public record RereadOwed(SideLabel side, Instant since, boolean flowIsRunning) {

    public RereadOwed {
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(since, "since");
    }

    /**
     * Ближайшие такты перечитают запись в пределах своего бюджета.
     *
     * <p>Помечено явно, как {@code SkipReevaluation.willBeReevaluated}: у
     * record'а Jackson выкладывает компоненты, а не выведенные методы, и без
     * пометки на экран приехал бы {@code undefined}.
     */
    @JsonProperty("willBeReread")
    public boolean willBeReread() {
        return flowIsRunning;
    }

    /** Перечитывания не будет, пока поток не запустят (INSP-16.2). */
    @JsonProperty("waitsForTheFlowToStart")
    public boolean waitsForTheFlowToStart() {
        return !flowIsRunning;
    }
}
