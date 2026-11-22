package org.tasksyncronizer.core.pairinspection;

import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;

/**
 * Пары, называющие идентификатор на любой из двух сторон, — один запрос на
 * оба поиска: консольный (INSP-1) и публичный (PUB-3).
 *
 * <p>Общий, а не повторённый в каждом: предикат, индексы V24 и порядок строк —
 * одно знание о том, как по номеру найти пару, и второй запрос рядом с первым
 * разошёлся бы с ним на первой же правке, ничего не сообщив. Чем поиски
 * различаются — инцидентами, метками сторон, фильтром по системе, — решает
 * каждый над этими строками сам.
 */
final class PairsNamingIdentifier {

    /**
     * Одна строка {@code entity_pair} в том объёме, который нужен обоим
     * поискам.
     */
    record Row(UUID pairId, UUID flowId, String selection, String externalIdA, String externalIdB,
               PairState state, Instant stateEnteredAt) {
    }

    private PairsNamingIdentifier() {
    }

    /**
     * Пары по их идентификаторам — те, что поиск нашёл по прежнему номеру
     * (INSP-17), в порядке потока и пары. Пары, которой уже нет, в ответе нет.
     */
    static List<Row> fetchByIds(DSLContext dsl, java.util.Collection<UUID> pairIds) {
        List<Row> rows = new ArrayList<>();
        if (pairIds.isEmpty()) {
            return rows;
        }
        for (Record row : dsl.select(ENTITY_PAIR.ID, ENTITY_PAIR.FLOW_ID, ENTITY_PAIR.SELECTION,
                        ENTITY_PAIR.EXTERNAL_ID_A, ENTITY_PAIR.EXTERNAL_ID_B, ENTITY_PAIR.STATE,
                        ENTITY_PAIR.STATE_ENTERED_AT)
                .from(ENTITY_PAIR)
                .where(ENTITY_PAIR.ID.in(pairIds))
                .orderBy(ENTITY_PAIR.FLOW_ID, ENTITY_PAIR.ID)) {
            rows.add(new Row(row.get(ENTITY_PAIR.ID), row.get(ENTITY_PAIR.FLOW_ID),
                    row.get(ENTITY_PAIR.SELECTION), row.get(ENTITY_PAIR.EXTERNAL_ID_A),
                    row.get(ENTITY_PAIR.EXTERNAL_ID_B), PairState.valueOf(row.get(ENTITY_PAIR.STATE)),
                    row.get(ENTITY_PAIR.STATE_ENTERED_AT).toInstant()));
        }
        return rows;
    }

    /**
     * Порядок предсказуемый — поток, затем сторона, — а не «по релевантности»:
     * оператор сверяет ответ с тем, что знает сам, и перестановка строк между
     * двумя одинаковыми запросами читается как изменение данных.
     */
    static List<Row> fetch(DSLContext dsl, String identifier) {
        List<Row> rows = new ArrayList<>();
        for (Record row : dsl.select(ENTITY_PAIR.ID, ENTITY_PAIR.FLOW_ID, ENTITY_PAIR.SELECTION,
                        ENTITY_PAIR.EXTERNAL_ID_A, ENTITY_PAIR.EXTERNAL_ID_B, ENTITY_PAIR.STATE,
                        ENTITY_PAIR.STATE_ENTERED_AT)
                .from(ENTITY_PAIR)
                .where(ENTITY_PAIR.EXTERNAL_ID_A.eq(identifier)
                        .or(ENTITY_PAIR.EXTERNAL_ID_B.eq(identifier)))
                .orderBy(ENTITY_PAIR.FLOW_ID,
                        // Сторона A прежде B, и через CASE, а не через
                        // сортировку по самому предикату: у пары, чья сторона A
                        // ещё не названа, `external_id_a = ?` даёт NULL, а не
                        // false, — и Postgres кладёт NULL-ы в убывающем порядке
                        // первыми, то есть ровно наоборот. Отказ тихий: порядок
                        // просто оказывается другим.
                        DSL.when(ENTITY_PAIR.EXTERNAL_ID_A.eq(identifier), 0).otherwise(1),
                        ENTITY_PAIR.SELECTION, ENTITY_PAIR.ID)) {

            rows.add(new Row(row.get(ENTITY_PAIR.ID), row.get(ENTITY_PAIR.FLOW_ID),
                    row.get(ENTITY_PAIR.SELECTION), row.get(ENTITY_PAIR.EXTERNAL_ID_A),
                    row.get(ENTITY_PAIR.EXTERNAL_ID_B), PairState.valueOf(row.get(ENTITY_PAIR.STATE)),
                    row.get(ENTITY_PAIR.STATE_ENTERED_AT).toInstant()));
        }
        return rows;
    }
}
