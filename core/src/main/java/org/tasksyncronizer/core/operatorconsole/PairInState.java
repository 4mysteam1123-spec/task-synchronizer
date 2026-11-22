package org.tasksyncronizer.core.operatorconsole;

import org.tasksyncronizer.core.pair.PairState;

import java.time.Instant;
import java.util.UUID;

/**
 * Одна пара потока в названном состоянии — строка, из которой оператор попадает
 * к её карточке (OPS-19).
 *
 * <p>Заведена потому, что раскладка пар по состояниям называет <b>числа</b>, а
 * карточка адресуется идентификатором пары (UI-15): из числа перейти некуда, и
 * без перечня требование «отовсюду, где пара названа, есть переход» осталось бы
 * невыполнимым ровно там, где оператор чаще всего начинает.
 *
 * @param waitingSince момент, с которого пара ждёт дольше всего, — у
 *                     {@code DEFERRED} и {@code null} у остальных. Это и есть
 *                     «строка застрявшего ожидания»: то же, что
 *                     {@code v_deferred_stuck} отдаёт пришедшему с {@code psql},
 *                     и по тому же поводу — TTL сравнивает именно старейшее
 *                     ожидание
 */
public record PairInState(
        UUID pairId,
        String selection,
        PairState state,
        String externalIdA,
        String externalIdB,
        Instant stateEnteredAt,
        Instant waitingSince) {
}
