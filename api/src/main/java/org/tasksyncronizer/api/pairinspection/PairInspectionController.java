package org.tasksyncronizer.api.pairinspection;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.tasksyncronizer.api.ApiError;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.pairinspection.LiveRecordReads;
import org.tasksyncronizer.core.pairinspection.PairCards;
import org.tasksyncronizer.core.pairinspection.PairSearch;
import org.tasksyncronizer.core.pairinspection.PairSearchResult;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Исследование пары по HTTP (INSP-1 — INSP-13).
 *
 * <p><b>Не под потоком, и это не вопрос раскладки путей.</b> Все пути разбора —
 * {@code /flows/{flowId}/…}, то есть спрашивают ровно то, чего оператор не
 * знает; этот по построению таким быть не может (INSP-1). Карточка адресуется
 * идентификатором пары, а не парой «поток плюс запись»: второй адрес того же
 * экрана — второе место, где решается, что считать состоянием пары (UI-15).
 *
 * <p>Своя способность, чужая поверхность: путь поднимается тем же флагом, что и
 * разбор, и закрыт той же единственной учётной записью (D128) — это работа
 * оператора, а не авторинг, и разбор с управлением потоками разведены намеренно
 * (OPS-17). Собственной цепочки фильтров безопасности не приносит: какие пути
 * анонимны, объявляет тот единственный модуль, который цепочкой владеет
 * (OPS-17.2).
 *
 * <p><b>Ни одного действия над парой</b> (INSP-13): все пути читающие, и это
 * проверяется. {@code entity_pair} — единственная запись о том, что с чем
 * спарено, восстановить её из двух систем нечем (F13), а решение оператора уже
 * имеет единственный путь — вставку {@code resolution} (D57, D71).
 *
 * <p>Живое чтение — тоже {@code GET}, и намеренно: оно ничего не меняет, а
 * {@code POST} на нём читался бы как действие над парой ровно там, где действий
 * нет. «Отдельное действие оператора» (INSP-8) означает отдельный запрос, а не
 * другой глагол.
 */
@RestController
@RequestMapping(PairInspectionController.PAIRS)
public class PairInspectionController {

    static final String PAIRS = "/api/console/pairs";

    private final PairSearch search;
    private final PairCards cards;
    private final LiveRecordReads liveReads;

    public PairInspectionController(
            PairSearch search, PairCards cards, LiveRecordReads liveReads) {

        this.search = Objects.requireNonNull(search, "search");
        this.cards = Objects.requireNonNull(cards, "cards");
        this.liveReads = Objects.requireNonNull(liveReads, "liveReads");
    }

    @Operation(summary = "Найти пару по идентификатору записи — по всему развёртыванию",
            description = "Вход — идентификатор, и только он: адрес записи входом не принимается,"
                    + " потому что шаблон адреса объявлен секцией конфигурации и обратимым быть не"
                    + " обязан, а разбор ссылки по необратимому шаблону даёт не «не нашлось», а"
                    + " чужую пару, показанную как своя. Несколько попаданий — нормальный ответ, а"
                    + " не неоднозначность сопоставления: две системы нумеруют записи независимо."
                    + " Ответ называет, где искали, и чего этот путь не находит.")
    @GetMapping
    public PairSearchResult search(@RequestParam String identifier) {
        return search.byIdentifier(identifier);
    }

    @Operation(summary = "Карточка пары: её хранимое состояние целиком, одним ответом",
            description = "Без единого обращения к внешним системам — карточку открывают чаще"
                    + " всего тогда, когда одна из них не отвечает. Строка пары, снапшот, чего пара"
                    + " ждёт и с какого момента, состояние прикрепления связей, её открытые"
                    + " инциденты и адреса записей. Единственное производное — подавлена ли пара"
                    + " под версией конфигурации, отличной от работающей.")
    @GetMapping("/{pairId}")
    public ResponseEntity<Object> card(@PathVariable UUID pairId) {
        return cards.of(pairId)
                .<ResponseEntity<Object>>map(ResponseEntity::ok)
                .orElseGet(PairInspectionController::noSuchPair);
    }

    @Operation(summary = "Прочитать обе стороны в живых системах — отдельным действием",
            description = "Одно действие читает обе стороны, а исходы по сторонам независимы:"
                    + " отказ одной не выбрасывает результат другой. Исход каждой стороны"
                    + " различает «система вернула пусто», «в доступе отказано» и «система не"
                    + " ответила» — и ни один из них не называется удалением: удалённая запись в"
                    + " обеих подключённых системах просто пропадает из выдачи, признак удаления"
                    + " не приходит никогда.")
    @GetMapping("/{pairId}/live")
    public ResponseEntity<Object> live(@PathVariable UUID pairId) {
        return liveReads.of(pairId)
                .<ResponseEntity<Object>>map(read -> ResponseEntity.ok(LiveReadView.of(read)))
                .orElseGet(PairInspectionController::noSuchPair);
    }

    @Operation(summary = "Закрытые инциденты пары — история, раскрываемая по требованию",
            description = "Карточка подаёт их числом: инцидент закрывается успехом повторной"
                    + " обработки, а не вставкой решения, поэтому закрытый инцидент — единственное"
                    + " на карточке доказательство, что исправление подействовало. Грузить историю"
                    + " на каждое открытие карточки при этом не за что.")
    @GetMapping("/{pairId}/incidents/closed")
    public List<SyncIncident> closedIncidents(@PathVariable UUID pairId) {
        return cards.closedIncidentsOf(pairId);
    }

    /**
     * Пары нет — 404 с названной причиной, а не пустая карточка: пустая
     * карточка читается как «пара есть, и она пуста», что о паре неверно всегда.
     */
    private static ResponseEntity<Object> noSuchPair() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiError.of("UNKNOWN_PAIR",
                "Такой пары нет. Идентификатор пары — не идентификатор записи: запись ищется"
                        + " поиском по идентификатору"));
    }
}
