package org.tasksyncronizer.core.pairinspection;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.Objects;

/**
 * Чем кончилось живое чтение одной стороны (INSP-8, INSP-9).
 *
 * <p>Исходы разведены намеренно и не сводятся друг к другу: они отправляют
 * оператора в три разных места — к идентификатору, к учётным данным, к самой
 * системе. Ровно те же три различает пробный прогон (DRY-11), и по той же
 * причине.
 *
 * <p><b>Ни один из них не называется удалением.</b> Платформа удаления не
 * обнаруживает: у обеих подключённых систем удалённая запись просто пропадает
 * из выдачи, признак удаления не приходит никогда. «Удалена» здесь —
 * утверждение о том, чего платформа структурно не знает, на экране, который
 * закрывает вопрос: после него никто не пойдёт смотреть в корзину.
 */
public sealed interface SideRead {

    SideLabel side();

    /**
     * Система ответила записью.
     *
     * <p>Нативное тело возвращается <b>как есть</b>, без вырезания полей по
     * эвристике имён: эвристика адресована хранению, где тело живёт долго
     * (D91), а показ, скрывший поле, соврал бы о том, что система держит. Цена
     * — что это тело не должно попасть и в журнал службы (по образцу DRY-13).
     */
    record Answered(SideLabel side, String externalId, Instant updatedAt, JsonNode payload)
            implements SideRead {

        public Answered {
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(payload, "payload");
        }
    }

    /**
     * Система вернула пусто — и это говорится теми же словами (INSP-9.1).
     * Удалением не называется: см. javadoc типа.
     */
    record EmptyAnswer(SideLabel side, String externalId) implements SideRead {
    }

    /**
     * В доступе отказано. Отказ по учётным данным приходит сюда же и никогда в
     * {@link EmptyAnswer} — в том числе когда клиентская библиотека подменила
     * тело и отказ приехал под другим статусом (CONN-21).
     */
    record AccessDenied(SideLabel side, String externalId, String detail) implements SideRead {
    }

    /** Система не ответила. */
    record SystemUnavailable(SideLabel side, String externalId, String detail)
            implements SideRead {
    }

    /**
     * Пара эту сторону ещё не называет: двойник не создан. <b>Не отказ
     * системы</b> — читать нечего, а не отказано (INSP-8.2).
     */
    record CounterpartNotCreated(SideLabel side) implements SideRead {
    }

    /**
     * Развёртывание не обслуживает коннектор, который сторона называет. Не
     * отказ системы и не отсутствие записи: диагноз развёртывания, и оператору
     * идти с ним в другое место.
     */
    record UnservedConnector(SideLabel side, String connector) implements SideRead {
    }
}
