package org.tasksyncronizer.app;

import org.jooq.DSLContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.api.ConsoleProperties;
import org.tasksyncronizer.api.pairinspection.PairInspectionController;
import org.tasksyncronizer.core.conflictconsole.ComparisonOfALiveRead;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pairinspection.LiveRecordReads;
import org.tasksyncronizer.core.pairinspection.PairCards;
import org.tasksyncronizer.core.pairinspection.PairSearch;

import java.time.Clock;

/**
 * Исследование пары (INSP-1 — INSP-14).
 *
 * <p>Тем же флагом, что и разбор, а не флагом управления потоками: это работа
 * оператора, а не авторинг, и разбор с управлением разведены намеренно
 * (OPS-17). Прецедент формы — пробный прогон и каталог полей: своя способность,
 * чужая поверхность, общий флаг.
 *
 * <p>Собственной цепочки фильтров безопасности не приносит: какие пути
 * анонимны, а какие требуют учётных данных, объявляет тот единственный модуль,
 * который цепочкой владеет (OPS-17.2).
 *
 * <p>Соединение — обычное, из пула, и advisory lock потока не берётся:
 * исследование ничего не пишет, а лок держится всю длительность задания —
 * карточка вставала бы в очередь за работающим тактом ровно тогда, когда её
 * открывают чаще всего (D34, INSP-14).
 *
 * <p>Коннекторы подаются <b>только</b> живому чтению. Сборка карточки их не
 * получает вовсе, и это не экономия: карточку открывают чаще всего тогда, когда
 * одна из систем не отвечает, и открытие, идущее в обе системы, падало бы ровно
 * на том случае, ради которого его открыли (INSP-5.2, INSP-8).
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = ConsoleProperties.ENABLED_PROPERTY, havingValue = "true")
class PairInspectionConfiguration {

    @Bean
    PairSearch pairSearch(DSLContext dsl, SyncIncidentRepository incidents) {
        return new PairSearch(dsl, incidents);
    }

    @Bean
    PairCards pairCards(DSLContext dsl, SyncIncidentRepository incidents) {
        return new PairCards(dsl, incidents);
    }

    /**
     * Живое чтение отдаёт оба ответа сравнению со снапшотом (OCC-5), если оно
     * поднято, — тем же флагом консоли (conflict-console).
     */
    @Bean
    LiveRecordReads liveRecordReads(
            DSLContext dsl, Connectors connectors, ObjectProvider<ComparisonOfALiveRead> comparison) {
        return new LiveRecordReads(dsl, connectors, Clock.systemUTC(),
                comparison.getIfAvailable(ComparisonOfALiveRead::none));
    }

    @Bean
    PairInspectionController pairInspectionController(
            PairSearch search, PairCards cards, LiveRecordReads liveReads) {
        return new PairInspectionController(search, cards, liveReads);
    }
}
