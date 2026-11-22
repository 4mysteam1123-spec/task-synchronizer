package org.tasksyncronizer.api;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.tasksyncronizer.core.operatorconsole.ConsoleService;
import org.tasksyncronizer.core.operatorconsole.IncompleteResolutionException;
import org.tasksyncronizer.core.operatorconsole.FlowHealth;
import org.tasksyncronizer.core.operatorconsole.IncidentCauseSummary;
import org.tasksyncronizer.core.operatorconsole.FlowProgress;
import org.tasksyncronizer.core.operatorconsole.JournalEntry;
import org.tasksyncronizer.core.operatorconsole.PairInState;
import org.tasksyncronizer.core.operatorconsole.Resolution;
import org.tasksyncronizer.core.operatorconsole.ResolutionAction;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * HTTP-поверхность разбора (OPS-1, OPS-17): что застряло, по какой причине,
 * куда идти чинить, и как отметить причину устранённой.
 *
 * <p><b>Собственный префикс пути и собственная настройка развёртывания</b>, но
 * <b>не</b> собственная цепочка фильтров безопасности: пути, доступные без
 * учётных данных, и пути, требующие их, объявляет тот единственный модуль,
 * который владеет цепочкой ({@link FlowAdminSecurity}) — иначе «что открыто»
 * перестаёт читаться в одном месте (OPS-17.2).
 *
 * <p>Транспорт и ничего кроме: экран не определяет «открытый инцидент» вторым,
 * независимым от представления способом (OPS-1) — он спрашивает то же, что
 * ответил бы {@code v_incidents_open} тому, кто пришёл с {@code psql}.
 */
@RestController
@RequestMapping(ConsoleController.CONSOLE)
public class ConsoleController {

    static final String CONSOLE = "/api/console";

    private final ConsoleService console;

    public ConsoleController(ConsoleService console) {
        this.console = Objects.requireNonNull(console, "console");
    }

    /**
     * Здоровье потоков развёртывания — по строке на поток, одним чтением
     * (OPS-20).
     *
     * <p>Стартовый экран оболочки (UI-16) спрашивает именно это и обновляется
     * сам: чтение по потоку стоило бы {@code N} запросов на опрос, а объявленный
     * порог и непринятые решения по одному потоку недостижимы вовсе — порог
     * живёт в конфигурационном документе, который отдаётся целиком, а решений
     * не отдаёт ни один адрес.
     *
     * <p>Развёртывание без потоков отвечает пустым перечнем, а не отказом
     * (OPS-20.3): «гореть нечему» — состояние, а не ошибка.
     */
    @GetMapping("/health")
    public List<FlowHealth> health() {
        return console.health();
    }

    /** Что открыто у этого потока — то же, что читается из представления. */
    @GetMapping("/flows/{flowId}/incidents")
    public List<SyncIncident> incidents(@PathVariable UUID flowId) {
        return console.openIncidents(flowId);
    }

    /**
     * Открытые инциденты потока, сведённые по причинам (OPS-23): строки
     * {@code v_incidents_by_cause} под итогом классификатора, посчитанным
     * базой, и объявленный порог потока рядом.
     *
     * <p>Отдельный адрес, а не обёртка над {@code /incidents}: тот отвечает
     * массивом и опрашивается таймером ради признака «есть новые», и сводка в
     * его ответе сломала бы форму для всех его читателей и нагрузила бы базу на
     * каждом тике (design Р4). Неизвестный поток — 404, отличимый от пустой
     * сводки (OPS-23.7).
     */
    @GetMapping("/flows/{flowId}/causes")
    public IncidentCauseSummary causes(@PathVariable UUID flowId) {
        return console.causesOf(flowId);
    }

    /**
     * Ход синхронизации: прогресс загрузки по «поток, выборка, сторона, scope»,
     * раскладка пар по состояниям D12 и положение watermark (OPS-14).
     *
     * <p>Читается из базы, а не из счётчиков процесса: развёртывание
     * многоузловое (N11), и оператор попадёт на узел, который эту загрузку не
     * ведёт.
     */
    @GetMapping("/flows/{flowId}/progress")
    public FlowProgress progress(@PathVariable UUID flowId) {
        return console.progressOf(flowId);
    }

    /**
     * Лента журнала одного потока, новейшее первым (OPS-12.2).
     *
     * <p>{@code limit} зажимается чтением, а не проверяется здесь: значение
     * уходит в SQL {@code LIMIT}, и «сколько строк отдаётся одним ответом» —
     * свойство чтения, а не транспорта, которым до него дошли.
     */
    @GetMapping("/flows/{flowId}/journal")
    public List<JournalEntry> journal(
            @PathVariable UUID flowId,
            @RequestParam(defaultValue = "100") int limit) {
        return console.journalOf(flowId, limit);
    }

    /**
     * Пары этого потока в названном состоянии — перечень, из которого оператор
     * попадает к карточке пары (OPS-19).
     *
     * <p>Заведён потому, что раскладка пар по состояниям называет числа, а
     * карточка адресуется идентификатором пары (UI-15): из числа перейти
     * некуда. Состояние {@code DEFERRED} даёт при этом ту же строку, что
     * {@code v_deferred_stuck} отдаёт пришедшему с {@code psql}, — с моментом,
     * с которого пара ждёт дольше всего.
     *
     * <p>Разбор состояния — у самого перечисления, а не {@code valueOf} здесь:
     * имя приходит из запроса, и неизвестное — ошибка вызывающего, а не дефект
     * службы; {@code valueOf} отвечает на оба одинаково.
     */
    @GetMapping("/flows/{flowId}/pairs")
    public List<PairInState> pairs(
            @PathVariable UUID flowId,
            @RequestParam String state,
            @RequestParam(defaultValue = "50") int limit) {

        return console.pairsInState(flowId, pairStateOf(state), limit);
    }

    private static PairState pairStateOf(String state) {
        try {
            return PairState.valueOf(state);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new UnknownPairStateException(state);
        }
    }

    /** Что по этому инциденту уже пробовали. */
    @GetMapping("/incidents/{incidentId}/decisions")
    public List<Resolution> decisions(@PathVariable UUID incidentId) {
        return console.decisionsFor(incidentId);
    }

    /**
     * Принять решение по инциденту (OPS-8).
     *
     * <p>Отвечает {@code 202 Accepted}, а не {@code 200}, и это не украшение:
     * вставка фиксирует намерение и лока потока не берёт, а двигает пару такт
     * своего потока под этим локом (D34). Оператор обязан увидеть «принято,
     * будет применено ближайшим тактом», а не «готово», — и у остановленного
     * потока тактов нет вовсе, о чём консоль говорит отдельно (OPS-8.2).
     */
    @PostMapping("/incidents/{incidentId}/decisions")
    public ResponseEntity<DecisionAccepted> decide(
            @PathVariable UUID incidentId, @RequestBody DecisionRequest request) {

        // Разбор — у самого перечисления, а не valueOf здесь: имя приходит из
        // тела запроса, и неизвестное — ошибка вызывающего, а не дефект службы;
        // valueOf отвечает на оба одинаково, и отличить их поверхности нечем.
        ResolutionAction action = ResolutionAction.of(request.action());
        ConsoleService.Decision accepted =
                console.decide(incidentId, action, request.revision());
        return ResponseEntity.accepted().body(new DecisionAccepted(
                accepted.resolutionId(), accepted.flowIsRunning(),
                accepted.flowIsRunning()
                        ? "accepted; the flow's next tick applies it"
                        : "accepted, and it will not be applied until this flow is started:"
                                + " decisions are applied by a tick, and a stopped flow has none"));
    }

    /**
     * Откатить watermark потока к названной границе (APL-7, OPS-8.4).
     *
     * <p>По потоку, а не по инциденту, и это единственная такая форма: причина,
     * ради которой рычаг заведён, — окно правок, уехавшее за курсор в тот
     * период, когда применяющей половины не существовало (CD-19), — принадлежит
     * потоку целиком, и посторонний инцидент в этой строке заставил бы такт по
     * дороге повторить чужую пару.
     *
     * <p>Отвечает {@code 202}, как и решение по инциденту, и по той же причине:
     * строка фиксирует намерение, а курсор двигает такт под локом потока.
     * Граница и причина обязательны — строка без границы отвергается здесь, а
     * не применяется по умолчанию, потому что такту сказать об этом уже некому.
     */
    @PostMapping("/flows/{flowId}/watermark-rewind")
    public ResponseEntity<DecisionAccepted> rewindWatermark(
            @PathVariable UUID flowId, @RequestBody RewindRequest request) {

        ConsoleService.Decision accepted = console.rewindWatermark(
                flowId, request.boundAsInstant(), request.reason());
        return ResponseEntity.accepted().body(new DecisionAccepted(
                accepted.resolutionId(), accepted.flowIsRunning(),
                accepted.flowIsRunning()
                        ? "accepted; the flow's next tick winds the cursor back and re-reads the"
                                + " window from there"
                        : "accepted, and it will not be applied until this flow is started:"
                                + " decisions are applied by a tick, and a stopped flow has none"));
    }

    /**
     * @param bound  граница отката, ISO-8601. Обязательна: откат без неё — это
     *               курсор, сдвинутый туда, куда посмотрел применяющий
     * @param reason почему; попадает в операторский журнал (OPS-12)
     */
    public record RewindRequest(String bound, String reason) {

        Instant boundAsInstant() {
            if (bound == null || bound.isBlank()) {
                // Разобрано здесь, чтобы «границы нет» и «граница не разобралась»
                // отвечали одинаково понятно: и то и другое — исправимая ошибка
                // запроса, а DateTimeParseException иначе уехал бы в 500.
                throw new IncompleteResolutionException(
                        "a watermark rewind names the bound it winds back to, as an ISO-8601"
                                + " instant (APL-7.2)");
            }
            try {
                return Instant.parse(bound);
            } catch (DateTimeParseException e) {
                throw new IncompleteResolutionException(
                        "'" + bound + "' is not an ISO-8601 instant, so there is nothing to wind"
                                + " the cursor back to (APL-7.2)");
            }
        }
    }

    /**
     * @param action   {@link ResolutionAction}, по имени
     * @param revision ревизия, которую пропускает {@code SKIP_REVISION}, и
     *                 ничто для остальных форм
     */
    public record DecisionRequest(String action, String revision) {
    }

    /**
     * @param flowIsRunning остановленный поток решение не применит — это то,
     *                      что консоль обязана сказать, а не показать решение
     *                      исполненным (OPS-8.2)
     */
    public record DecisionAccepted(UUID id, boolean flowIsRunning, String status) {
    }
}
