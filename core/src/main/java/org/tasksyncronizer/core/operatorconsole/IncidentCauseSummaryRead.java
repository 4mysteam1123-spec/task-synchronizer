package org.tasksyncronizer.core.operatorconsole;

import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Isolation;
import org.jooq.Readonly;
import org.jooq.Record;
import org.jooq.Record1;
import org.jooq.Select;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.jooq.tables.VIncidentsByCause;
import org.tasksyncronizer.core.orchestration.UnknownFlowException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.VFlowHealth.V_FLOW_HEALTH;
import static org.tasksyncronizer.core.jooq.tables.VIncidentsByCause.V_INCIDENTS_BY_CAUSE;
import static org.tasksyncronizer.core.jooq.tables.VIncidentsOpen.V_INCIDENTS_OPEN;

/**
 * Сводка открытых инцидентов потока по причинам — <b>одним</b> чтением над
 * представлениями разбора (OPS-23).
 *
 * <p>Строки причин — {@code v_incidents_by_cause} как есть, итог по
 * классификатору — запрос над {@code v_incidents_open}, порог — колонка
 * {@code v_flow_health}. Ни одно из трёх не пересобирается здесь заново:
 * пришедший с {@code psql} читает те же представления, и экран обязан
 * спрашивать то же (OPS-1, N8). Тот же запрос итога записан в runbook.
 *
 * <p><b>Один момент.</b> Три запроса идут одной транзакцией
 * {@code repeatable read, read only}: под уровнем по умолчанию каждый оператор
 * брал бы свой снимок, и инцидент, поднятый тактом между двумя запросами, дал
 * бы итог, не сходящийся со строками, — ровно то расхождение, ради отсутствия
 * которого итог считает база (design Р2).
 *
 * <p>Уровень и {@code read only} — свойствами транзакции jOOQ, а не оператором
 * {@code set transaction}: {@code DefaultTransactionProvider} выставляет их на
 * соединение на время транзакции и возвращает прежние при фиксации и при
 * откате, так что ни то, ни другое не переживает чтения и не достаётся тому,
 * кто возьмёт соединение из пула следом. Применяются они только к транзакции
 * верхнего уровня, поэтому чтение открывает транзакцию само и должно получать
 * контекст, в транзакции ещё не стоящий: вложенная их молча не получит.
 *
 * <p>Чтение остаётся чтением: пуловое соединение, никакого advisory lock потока
 * (D34) и ни одной записи — {@code read only} превращает случайную запись в
 * отказ, а не в тихий успех.
 */
public final class IncidentCauseSummaryRead {

    /**
     * @throws UnknownFlowException у потока нет строки {@code v_flow_health} —
     *         отказ, отличимый от пустой сводки (OPS-23.7)
     */
    public IncidentCauseSummary of(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(flowId, "flowId");
        return dsl.transactionResult(configuration -> {
            DSLContext tx = DSL.using(configuration);
            Integer threshold = thresholdQuery(tx, flowId).fetchOptional()
                    .orElseThrow(() -> new UnknownFlowException(flowId))
                    .value1();
            Map<IncidentClassifier, List<IncidentCauseSummary.Cause>> causes = causesOf(tx, flowId);
            return new IncidentCauseSummary(flowId, threshold, totalsOf(tx, flowId, causes));
        }, Isolation.REPEATABLE_READ, Readonly.READONLY);
    }

    /**
     * Порог потока — одна колонка {@code v_flow_health} с фильтром по потоку.
     *
     * <p>Представление простое, без группировки, и разворачивается в запрос:
     * подзапросы невыбранных колонок из плана уходят вместе с ними. Не надежда
     * на планировщик, а его устройство, и закреплено тестом — запасного чтения
     * порога из документа нет сознательно (design Р5).
     */
    static Select<Record1<Integer>> thresholdQuery(DSLContext dsl, UUID flowId) {
        return dsl.select(V_FLOW_HEALTH.THRESHOLD_PAIRS_PER_CAUSE)
                .from(V_FLOW_HEALTH)
                .where(V_FLOW_HEALTH.FLOW_ID.eq(flowId));
    }

    /**
     * Строки причин по классификатору, в порядке представления.
     *
     * <p>Порядок — запросом: уровень потока первым (при объявленном пороге такая
     * причина останавливает поток при любом числе пар, OPS-11.3), затем по
     * числу пар, затем свежесть, и отпечаток последним — ради устойчивого
     * порядка при равенстве. Раскладка под классификаторы порядка не трогает.
     */
    private static Map<IncidentClassifier, List<IncidentCauseSummary.Cause>> causesOf(
            DSLContext tx, UUID flowId) {

        VIncidentsByCause c = V_INCIDENTS_BY_CAUSE;
        Map<IncidentClassifier, List<IncidentCauseSummary.Cause>> byClassifier = new LinkedHashMap<>();
        for (Record row : tx.select(c.CLASSIFIER, c.CAUSE_DETAIL, c.PAIRS, c.OCCURRENCES,
                        c.FIRST_SEEN_AT, c.LAST_SEEN_AT, c.PAIRS_REREAD_OWED, c.PAIRS_REFIRED_AFTER_DECISION)
                .from(c)
                .where(c.FLOW_ID.eq(flowId))
                .orderBy(DSL.field(c.PAIRS.eq(0L)).desc(), c.PAIRS.desc(), c.LAST_SEEN_AT.desc(),
                        c.CAUSE_FINGERPRINT)) {

            IncidentClassifier classifier = IncidentClassifier.valueOf(row.get(c.CLASSIFIER));
            byClassifier.computeIfAbsent(classifier, key -> new ArrayList<>())
                    .add(new IncidentCauseSummary.Cause(
                            classifier,
                            // Тем же разбором, что строка инцидента, — отсюда и
                            // отпечаток в том же месте ответа (design Р3).
                            IncidentDetail.fromStoredJson(classifier, row.get(c.CAUSE_DETAIL)),
                            row.get(c.PAIRS),
                            row.get(c.OCCURRENCES).longValue(),
                            row.get(c.FIRST_SEEN_AT).toInstant(),
                            row.get(c.LAST_SEEN_AT).toInstant(),
                            // Оба числа — ответ представления, как и число пар
                            // (OPS-23, D150): посчитанные здесь, они были бы
                            // вторым ответом на «подействовало ли решение».
                            row.get(c.PAIRS_REREAD_OWED),
                            row.get(c.PAIRS_REFIRED_AFTER_DECISION)));
        }
        return byClassifier;
    }

    /**
     * Итог по классификатору, посчитанный базой, с его причинами под ним.
     *
     * <p>Различные пары и инциденты уровня потока — из {@code v_incidents_open},
     * число причин — числом строк {@code v_incidents_by_cause} этого
     * классификатора: у открытых инцидентов отпечатка в представлении нет.
     * Сложить итог из строк причин нельзя — пара под двумя причинами одного
     * классификатора сосчиталась бы дважды (OPS-23.2).
     */
    private static List<IncidentCauseSummary.ClassifierCauses> totalsOf(
            DSLContext tx, UUID flowId, Map<IncidentClassifier, List<IncidentCauseSummary.Cause>> causes) {

        var o = V_INCIDENTS_OPEN;
        VIncidentsByCause c = V_INCIDENTS_BY_CAUSE.as("c");
        Field<Integer> pairs = DSL.countDistinct(o.PAIR_ID).as("pairs");
        Field<Integer> flowLevel = DSL.count().filterWhere(o.PAIR_ID.isNull());
        Field<Integer> causeCount = DSL.field(DSL.selectCount()
                        .from(c)
                        .where(c.FLOW_ID.eq(o.FLOW_ID))
                        .and(c.CLASSIFIER.eq(o.CLASSIFIER)))
                .as("causes");

        List<IncidentCauseSummary.ClassifierCauses> totals = new ArrayList<>();
        for (Record row : tx.select(o.CLASSIFIER, pairs, flowLevel.as("flow_level_incidents"), causeCount)
                .from(o)
                .where(o.FLOW_ID.eq(flowId))
                .groupBy(o.FLOW_ID, o.CLASSIFIER)
                .orderBy(DSL.field(flowLevel.gt(0)).desc(), DSL.countDistinct(o.PAIR_ID).desc(),
                        o.CLASSIFIER)) {

            IncidentClassifier classifier = IncidentClassifier.valueOf(row.get(o.CLASSIFIER));
            totals.add(new IncidentCauseSummary.ClassifierCauses(
                    classifier,
                    row.get(pairs.getName(), Long.class),
                    row.get(causeCount.getName(), Long.class),
                    row.get("flow_level_incidents", Long.class),
                    causes.getOrDefault(classifier, List.of())));
        }
        return totals;
    }
}
