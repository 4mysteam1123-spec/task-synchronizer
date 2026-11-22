package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.orchestration.UnknownFlowException;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;
import static org.tasksyncronizer.core.jooq.tables.LinkAttachment.LINK_ATTACHMENT;
import static org.tasksyncronizer.core.jooq.tables.LoadProgress.LOAD_PROGRESS;
import static org.tasksyncronizer.core.jooq.tables.Watermark.WATERMARK;

/**
 * Что консоль отвечает на вопросы оператора — читая ровно то, что читал бы он
 * сам из представлений (OPS-1).
 *
 * <p><b>Не второе определение «открытого инцидента».</b> Экран и запрос к
 * представлению обязаны отвечать одинаково, иначе первая же правка разведёт их,
 * и оператор, пользующийся обоими, найдёт расхождение в самый неподходящий
 * момент.
 *
 * <p>Работает через пул, а не под advisory lock потока: всё здесь — чтение,
 * кроме приёма решения, которое лока сознательно не берёт (OPS-8, D34).
 */
public final class ConsoleService {

    /**
     * Сколько записей журнала отдаётся одним ответом, самое большее.
     *
     * <p>Число выбрано как «заведомо больше, чем читают глазами, и заведомо
     * меньше, чем стоит держать в памяти»; лента отсортирована новейшим
     * первым, так что обрезается всегда хвост.
     */
    static final int MAX_JOURNAL_PAGE = 1000;

    /**
     * Сколько пар одного состояния отдаётся одним ответом, самое большее.
     *
     * <p>Меньше, чем журнальная лента, и намеренно: журнал читают лентой, а
     * перечень пар — это путь к <em>одной</em> паре, и сотня строк уже больше,
     * чем оператор просматривает глазами.
     */
    static final int MAX_PAIRS_PAGE = 200;

    private final DSLContext dsl;
    private final SyncIncidentRepository incidents;
    private final ResolutionRepository resolutions;
    private final OperatorJournal journal;
    private final FlowStateRepository states;
    private final FlowHealthRead health = new FlowHealthRead();
    private final IncidentCauseSummaryRead causes = new IncidentCauseSummaryRead();
    private final String actor;
    private final Clock clock;

    public ConsoleService(
            DSLContext dsl,
            SyncIncidentRepository incidents,
            ResolutionRepository resolutions,
            OperatorJournal journal,
            FlowStateRepository states,
            String actor,
            Clock clock) {

        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.resolutions = Objects.requireNonNull(resolutions, "resolutions");
        this.journal = Objects.requireNonNull(journal, "journal");
        this.states = Objects.requireNonNull(states, "states");
        this.actor = Objects.requireNonNull(actor, "actor");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Здоровье всех потоков развёртывания — по строке на поток, одним чтением
     * (OPS-20).
     *
     * <p>Отвечает на вопрос «в каком потоке что-то требует человека» до того,
     * как оператор выбрал поток: собранное из чтений по потоку было бы вторым
     * определением того, что считать открытым (OPS-1), а два поля строки —
     * объявленный порог и непринятые решения — по одному потоку недостижимы
     * вовсе.
     */
    public List<FlowHealth> health() {
        return health.of(dsl);
    }

    public List<SyncIncident> openIncidents(UUID flowId) {
        return incidents.open(dsl, flowId);
    }

    /**
     * Открытые инциденты потока, сведённые по причинам, — одним чтением,
     * посчитанным базой (OPS-23).
     *
     * <p>Отдельно от {@link #openIncidents}, а не внутри его ответа: список
     * опрашивается таймером ради признака «есть новые», и сводка на каждом тике
     * была бы лишней работой базы (design Р4). Поэтому два этих чтения одного
     * момента не описывают, и экран говорит это, а не сверяет их числа.
     */
    public IncidentCauseSummary causesOf(UUID flowId) {
        return causes.of(dsl, flowId);
    }

    /**
     * Лента журнала, не длиннее того, что имеет смысл отдать одним ответом.
     *
     * <p>Зажимается здесь, а не в контроллере: {@code limit} уходит в SQL
     * {@code LIMIT} на пуловом соединении, и обе крайности — отказ Postgres на
     * отрицательном значении и гидратация всего журнала потока на огромном —
     * принадлежат этому чтению, а не тому, каким транспортом до него дошли.
     */
    public List<JournalEntry> journalOf(UUID flowId, int limit) {
        return journal.of(dsl, flowId, Math.clamp(limit, 1, MAX_JOURNAL_PAGE));
    }

    public List<Resolution> decisionsFor(UUID incidentId) {
        return resolutions.forIncident(dsl, incidentId);
    }

    /**
     * Принимает решение и сообщает, применится ли оно в обозримое время.
     *
     * <p>Состояние потока читается здесь, а не выводится экраном: у
     * остановленного потока тактов нет, поэтому решение останется
     * непримененным, и сказать это обязана сама поверхность — иначе оператор
     * вставит решение и будет ждать вечно (OPS-8.2).
     */
    public Decision decide(UUID incidentId, ResolutionAction action, String revision) {
        SyncIncident incident = incidents.find(dsl, incidentId)
                .orElseThrow(() -> new UnknownIncidentException(incidentId));
        Resolution resolution = switch (action) {
            case RETRY_CAUSE -> {
                // Refused here, on the one list both places read (OPS-26):
                // accepted, the tick would stamp it applied and move nothing.
                if (!incident.classifier().retryable()) {
                    throw new RetryNotApplicableException(incident.classifier());
                }
                yield Resolution.retryCause(incidentId, incident.flowId(), actor);
            }
            case SKIP_REVISION ->
                    Resolution.skipRevision(incidentId, incident.flowId(), actor, revision);
            // Форма, которая относится к потоку, а не к причине (APL-7), и
            // потому не принимается путём, начинающимся с идентификатора
            // инцидента. Отклоняется по имени, а не проваливается в одну из
            // соседних: принятая здесь, она назвала бы посторонний инцидент,
            // и такт по дороге повторил бы его пару.
            case REWIND_WATERMARK -> throw new UnknownResolutionActionException(
                    action + " is about the flow rather than about this incident;"
                            + " it is accepted for a flow and names its own bound (APL-7)");
            // Решения об одной паре принимаются формой пары, которая несёт то,
            // что оператору показали (DEC-6), — не путём, начинающимся с
            // одного идентификатора инцидента.
            case TAKE_SIDE, CARRY_DELETION, RESTORE_RECORD, REREAD_PAIR ->
                    throw new UnknownResolutionActionException(action + " is a decision about one pair;"
                            + " it is accepted by its own form — take-side, carry-deletion, restore-record"
                            + " or reread — with what the operator was shown (DEC-6)");
        };
        // Решение и запись о нём — одна транзакция, как сохранение конфигурации
        // и его запись. Порознь: решение принято и будет применено ближайшим
        // тактом, а в журнале — том самом, ради «кто это сделал» и заведённом, —
        // его нет. Журнал, расходящийся с тем, что произошло, хуже
        // отсутствующего: по нему принимают решения, считая его полным (D132).
        UUID id = dsl.transactionResult(configuration -> {
            DSLContext tx = DSL.using(configuration);
            UUID accepted = resolutions.accept(tx, resolution, clock.instant());
            journal.record(tx, incident.flowId(), JournalAction.DECISION_ACCEPTED, actor,
                    action + " on incident " + incidentId);
            return accepted;
        });
        boolean running = states.find(dsl, incident.flowId())
                .filter(FlowState.ACTIVE::equals)
                .isPresent();
        return new Decision(id, running);
    }

    /**
     * Принимает откат watermark потока — единственную форму решения, которая
     * относится к потоку, а не к причине (APL-7, OPS-8.4).
     *
     * <p>Граница и причина проверяются здесь, на приёме, а не при применении:
     * такт, встретивший строку без границы, не имеет никого, кому об этом
     * сказать, — оператора рядом уже нет, а инцидента, который бы это показал,
     * у этой формы нет по построению.
     *
     * <p>Само применение — тактом потока под его локом, как у любой другой
     * формы: строка фиксирует намерение и курсора не двигает. Отсюда и то же
     * предупреждение об остановленном потоке (OPS-8.2).
     */
    public Decision rewindWatermark(UUID flowId, Instant bound, String reason) {
        // The flow is resolved before the row is built, exactly as `decide`
        // resolves the incident it names. `resolution.flow_id` references
        // `flow`, so a typed identifier that names none would otherwise reach
        // Postgres and come back as a foreign-key violation nothing maps: a 500
        // with a constraint name in it, for a mistake the operator can see and
        // correct (OPS-17.1).
        FlowState state = states.find(dsl, flowId).orElseThrow(() -> new UnknownFlowException(flowId));
        Resolution resolution = Resolution.rewindWatermark(flowId, actor, bound, reason);
        UUID id = dsl.transactionResult(configuration -> {
            DSLContext tx = DSL.using(configuration);
            UUID accepted = resolutions.accept(tx, resolution, clock.instant());
            journal.record(tx, flowId, JournalAction.DECISION_ACCEPTED, actor,
                    ResolutionAction.REWIND_WATERMARK + " to " + bound + ": " + reason);
            return accepted;
        });
        return new Decision(id, state == FlowState.ACTIVE);
    }

    /**
     * Пары этого потока в названном состоянии — перечень, которого требует
     * переход из раскладки пар по состояниям в карточку пары (OPS-19).
     *
     * <p>Ограничен числом, и это не защита от злоупотребления: раскладка
     * называет счёт, который у идущей загрузки бывает шестизначным, а перечень
     * заведён затем, чтобы оператор попал в <em>одну</em> пару, а не выгрузил
     * все. Старейшие первыми: пара, стоящая в состоянии дольше всех, — та, ради
     * которой раскладку и открыли.
     *
     * <p>Момент старейшего незакрытого ожидания приезжает вместе со строкой, а
     * не запросом на строку: у отложенной пары это и есть «с какого момента
     * ждём», то же, что читает истечение TTL, — а запрос на пару был бы N+1 по
     * тому же индексу. Спрашивается он <b>после</b> того, как страница
     * прочитана, и <b>про её пары</b>: агрегат по всему потоку читал бы все
     * незакрытые ожидания ради украшения полусотни строк — и тем дороже, чем
     * больше отложенных пар, то есть ровно тогда, когда этот экран открывают.
     */
    public List<PairInState> pairsInState(UUID flowId, PairState state, int limit) {
        Objects.requireNonNull(state, "state");
        var rows = dsl.select(ENTITY_PAIR.ID, ENTITY_PAIR.SELECTION,
                        ENTITY_PAIR.EXTERNAL_ID_A, ENTITY_PAIR.EXTERNAL_ID_B,
                        ENTITY_PAIR.STATE_ENTERED_AT)
                .from(ENTITY_PAIR)
                .where(ENTITY_PAIR.FLOW_ID.eq(flowId))
                .and(ENTITY_PAIR.STATE.eq(state.name()))
                .orderBy(ENTITY_PAIR.STATE_ENTERED_AT, ENTITY_PAIR.ID)
                .limit(Math.clamp(limit, 1, MAX_PAIRS_PAGE))
                .fetch();
        Map<UUID, Instant> waitingSince = state == PairState.DEFERRED
                ? new PendingOperations().oldestUnresolvedFor(dsl, rows.getValues(ENTITY_PAIR.ID))
                : Map.of();
        List<PairInState> pairs = new ArrayList<>();
        for (Record row : rows) {
            UUID pairId = row.get(ENTITY_PAIR.ID);
            pairs.add(new PairInState(pairId, row.get(ENTITY_PAIR.SELECTION), state,
                    row.get(ENTITY_PAIR.EXTERNAL_ID_A), row.get(ENTITY_PAIR.EXTERNAL_ID_B),
                    row.get(ENTITY_PAIR.STATE_ENTERED_AT).toInstant(),
                    waitingSince.get(pairId)));
        }
        return pairs;
    }

    /** Ход синхронизации одного потока (OPS-14). */
    public FlowProgress progressOf(UUID flowId) {
        return new FlowProgress(
                flowId, pairsByState(flowId), loads(flowId), watermarks(flowId),
                linksAreWaiting(flowId));
    }

    private Map<String, Long> pairsByState(UUID flowId) {
        Map<String, Long> byState = new LinkedHashMap<>();
        dsl.select(ENTITY_PAIR.STATE, org.jooq.impl.DSL.count())
                .from(ENTITY_PAIR)
                .where(ENTITY_PAIR.FLOW_ID.eq(flowId))
                .groupBy(ENTITY_PAIR.STATE)
                .forEach(row -> byState.put(row.value1(), row.value2().longValue()));
        return byState;
    }

    private List<FlowProgress.SelectionLoad> loads(UUID flowId) {
        List<FlowProgress.SelectionLoad> loads = new ArrayList<>();
        for (Record row : dsl.select(LOAD_PROGRESS.SELECTION, LOAD_PROGRESS.SIDE, LOAD_PROGRESS.SCOPE,
                        LOAD_PROGRESS.PAGE_CURSOR, LOAD_PROGRESS.RECORDS_READ,
                        LOAD_PROGRESS.RECORDS_WRITTEN)
                .from(LOAD_PROGRESS)
                .where(LOAD_PROGRESS.FLOW_ID.eq(flowId))
                .orderBy(LOAD_PROGRESS.SELECTION, LOAD_PROGRESS.SIDE)) {

            loads.add(new FlowProgress.SelectionLoad(
                    row.get(LOAD_PROGRESS.SELECTION),
                    row.get(LOAD_PROGRESS.SIDE),
                    row.get(LOAD_PROGRESS.SCOPE),
                    row.get(LOAD_PROGRESS.PAGE_CURSOR) == null,
                    row.get(LOAD_PROGRESS.RECORDS_READ),
                    row.get(LOAD_PROGRESS.RECORDS_WRITTEN)));
        }
        return loads;
    }

    private List<FlowProgress.SelectionWatermark> watermarks(UUID flowId) {
        // The document the flow runs now, read once for every row: whether a
        // side is polled is a property of the document and not of the row, and
        // the row of a side that stopped being polled is exactly the one that
        // must say so (OPS-14.4). A flow with no document yet polls nothing and
        // has no rows either; the envelope's reader reads such a flow as polling.
        JsonNode document = new FlowConfigRepository().find(dsl, flowId)
                .map(StoredFlowConfig::document)
                .orElse(null);
        List<FlowProgress.SelectionWatermark> watermarks = new ArrayList<>();
        for (Record row : dsl.select(WATERMARK.SELECTION, WATERMARK.SIDE, WATERMARK.SCOPE,
                        WATERMARK.WATERMARK_, WATERMARK.ADVANCED_AT)
                .from(WATERMARK)
                .where(WATERMARK.FLOW_ID.eq(flowId))
                .orderBy(WATERMARK.SELECTION, WATERMARK.SIDE)) {

            watermarks.add(new FlowProgress.SelectionWatermark(
                    row.get(WATERMARK.SELECTION),
                    row.get(WATERMARK.SIDE),
                    row.get(WATERMARK.SCOPE),
                    row.get(WATERMARK.WATERMARK_).toInstant(),
                    row.get(WATERMARK.ADVANCED_AT).toInstant(),
                    document == null || FlowConfigEnvelope.polled(
                            document, SideLabel.valueOf(row.get(WATERMARK.SIDE)))));
        }
        return watermarks;
    }

    /**
     * Ждёт ли фаза связей прочтения всех выборок.
     *
     * <p>Отдельный признак, а не вывод из чисел: связь ищется среди пар потока
     * целиком (D121), поэтому до тех пор, пока хоть одна выборка не прочитана,
     * связи не привязываются вовсе — и «строк на привязку много, а привязано
     * ноль» без этой пометки читается как поломка.
     */
    private boolean linksAreWaiting(UUID flowId) {
        boolean somethingOutstanding = dsl.fetchExists(dsl.selectOne()
                .from(LINK_ATTACHMENT)
                .where(LINK_ATTACHMENT.FLOW_ID.eq(flowId))
                .and(LINK_ATTACHMENT.ATTACHED_AT.isNull()));
        boolean aSideStillReading = dsl.fetchExists(dsl.selectOne()
                .from(LOAD_PROGRESS)
                .where(LOAD_PROGRESS.FLOW_ID.eq(flowId))
                .and(LOAD_PROGRESS.PAGE_CURSOR.isNotNull()));
        return somethingOutstanding && aSideStillReading;
    }

    /** @param flowIsRunning остановленный поток решение не применит (OPS-8.2) */
    public record Decision(UUID resolutionId, boolean flowIsRunning) {
    }
}
