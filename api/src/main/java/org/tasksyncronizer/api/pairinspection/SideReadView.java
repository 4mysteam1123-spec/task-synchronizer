package org.tasksyncronizer.api.pairinspection;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.pairinspection.SideRead;

import java.time.Instant;

/**
 * Исход живого чтения одной стороны — с исходом, названным <b>кодом</b>
 * (INSP-8).
 *
 * <p>Форма нужна потому, что {@link SideRead} — запечатанный интерфейс: его
 * ветви сериализуются полями, и «пусто» от «отказано» браузер отличал бы по
 * тому, какое поле отсутствует, — то есть по случайности представления.
 *
 * <p>Код отказа не переводится (UI-10): надпись оператору пишет оболочка,
 * по-русски, а в теле остаётся то, что можно искать в журнале и в переписке.
 *
 * @param outcome одно из: {@code ANSWERED}, {@code EMPTY_ANSWER},
 *                {@code ACCESS_DENIED}, {@code SYSTEM_UNAVAILABLE},
 *                {@code COUNTERPART_NOT_CREATED}, {@code UNSERVED_CONNECTOR}.
 *                Ни одно из них не называется удалением: платформа удаления не
 *                обнаруживает вовсе (INSP-9)
 * @param payload нативное тело, как его вернула система, — без вырезания полей
 *                по эвристике имён (по образцу DRY-13)
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SideReadView(
        String side,
        String outcome,
        String externalId,
        Instant updatedAt,
        JsonNode payload,
        String detail,
        String connector) {

    public static SideReadView of(SideRead read) {
        return switch (read) {
            case SideRead.Answered answered -> new SideReadView(answered.side().name(), "ANSWERED",
                    answered.externalId(), answered.updatedAt(), answered.payload(), null, null);
            case SideRead.EmptyAnswer empty -> new SideReadView(empty.side().name(), "EMPTY_ANSWER",
                    empty.externalId(), null, null, null, null);
            case SideRead.AccessDenied denied -> new SideReadView(denied.side().name(),
                    "ACCESS_DENIED", denied.externalId(), null, null, denied.detail(), null);
            case SideRead.SystemUnavailable unavailable -> new SideReadView(
                    unavailable.side().name(), "SYSTEM_UNAVAILABLE", unavailable.externalId(),
                    null, null, unavailable.detail(), null);
            case SideRead.CounterpartNotCreated absent -> new SideReadView(absent.side().name(),
                    "COUNTERPART_NOT_CREATED", null, null, null, null, null);
            case SideRead.UnservedConnector unserved -> new SideReadView(unserved.side().name(),
                    "UNSERVED_CONNECTOR", null, null, null, null, unserved.connector());
        };
    }
}
