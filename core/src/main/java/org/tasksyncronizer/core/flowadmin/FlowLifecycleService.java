package org.tasksyncronizer.core.flowadmin;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;
import org.postgresql.util.PSQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.activation.FlowActivation;
import org.tasksyncronizer.core.activation.FlowActivationResult;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigSaveResult;
import org.tasksyncronizer.core.flowconfig.FlowConfigService;
import org.tasksyncronizer.core.flowconfig.StoredConfigState;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.operatorconsole.JournalAction;
import org.tasksyncronizer.core.operatorconsole.OperatorJournal;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.orchestration.UnknownFlowException;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.Flow.FLOW;

/**
 * Жизненный цикл потока: завести, настроить, запустить, остановить, прочитать,
 * удалить — всё, что делает поверхность управления, без единого упоминания
 * HTTP (FAPI-2…FAPI-5, FAPI-7, FAPI-8, FAPI-9).
 *
 * <p>Разделение с транспортом не косметическое: ни одно свойство ниже не
 * зависит от того, как запрос пришёл, — и ровно поэтому все они проверяются без
 * поднятого веб-слоя, а модуль {@code api/} остаётся отображением исходов в
 * коды ответа.
 *
 * <p><b>Три обращения вместо одного «активировать с документом».</b> Опасность
 * такого разбиения — поставить в расписание поток, чей документ потом отвергли,
 * — снимается не порядком вызовов, а состоянием: {@code ACTIVE} недостижимо для
 * потока без конфигурации (FAPI-4.4), поэтому такая последовательность
 * недостижима, а не запрещена дисциплиной вызывающего.
 *
 * <p><b>Advisory lock потока не берётся ни одной операцией.</b> Ни одна из них
 * не меняет строк {@code entity_pair}, а лок держится всю длительность
 * задания: сохранение, взявшее его, ждало бы конца идущего цикла потока, а
 * остановка, взявшая его, не смогла бы остановить занятый поток — то есть ровно
 * тот случай, когда остановка нужнее всего. Проверяется тестами
 * {@code SavePathTakesNoFlowLockTest} и {@code AdminSavePathTakesNoFlowLockTest};
 * «привести в соответствие с правилом D34» — это и есть та благонамеренная
 * правка, которая их сломает.
 */
public final class FlowLifecycleService {

    private static final Logger LOG = LoggerFactory.getLogger(FlowLifecycleService.class);

    /** SQLSTATE {@code foreign_key_violation}. */
    private static final String FOREIGN_KEY_VIOLATION = "23503";

    /** SQLSTATE {@code unique_violation} — сюда приходит занятое имя потока. */
    private static final String UNIQUE_VIOLATION = "23505";

    /** SQLSTATE {@code check_violation} — сюда приходит имя, которое именем не является. */
    private static final String CHECK_VIOLATION = "23514";

    /**
     * Индекс, держащий уникальность имени по нормализованному значению.
     *
     * <p>Отказ опознаётся по нему, а не по одному коду состояния: в этой же
     * транзакции пишется строка журнала, и «имя занято», сказанное про чужое
     * нарушение уникальности, было бы неверным ответом на настоящий дефект.
     */
    private static final String FLOW_NAME_INDEX = "flow_name_is_unique";

    /**
     * Ограничение, держащее правило «пустая строка именем не является».
     *
     * <p>Схема здесь строго строже проверки ниже: {@code isBlank()} отвергает
     * строку из одних пробельных символов, а ограничение — ещё и из
     * управляющих. Строгость эта нужна читающей стороне ({@code FlowSummary}
     * отвергает пустое имя, и отвергает им весь перечень потоков), но заводит
     * зазор: имя, которое проверка пропустила, а схема не приняла. Оно
     * приходит сюда отказом базы и отвечает названной причиной, а не пятисотым
     * кодом, — правило разошлось бы с проверкой молча, и разошлось бы именно
     * на этом зазоре.
     */
    private static final String FLOW_NAME_IS_NOT_BLANK = "flow_name_is_not_blank";

    /**
     * Предел длины отображаемого имени.
     *
     * <p>Требованием не назван и взят из свойства хранилища: уникальность
     * держит btree-индекс по нормализованному значению, а он отказывает на
     * слишком длинном ключе отказом базы, который дошёл бы до вызывающего
     * пятисотым кодом. Названный отказ лучше.
     */
    private static final int MAX_NAME_LENGTH = 200;

    private final DSLContext dsl;
    private final FlowConfigRepository configs;
    private final FlowConfigService configService;
    private final FlowStateRepository states;
    private final FlowConfigRevisionRepository revisions;
    private final EntityPairRepository pairs;
    private final FlowActivation activation;
    private final FlowJobScheduler scheduler;
    private final OperatorJournal journal;
    private final String actor;

    /**
     * Что держит документ потока помимо его собственного состояния (D146).
     *
     * <p>Порт, а не запрос: хранилище проходов покрытия принадлежит другой
     * способности, и путь сохранения знает о ней одно — идёт ли по потоку
     * перечисление.
     */
    private final RunningCoveragePasses coveragePasses;

    public FlowLifecycleService(
            DSLContext dsl,
            FlowConfigRepository configs,
            FlowConfigService configService,
            FlowStateRepository states,
            FlowConfigRevisionRepository revisions,
            EntityPairRepository pairs,
            FlowActivation activation,
            FlowJobScheduler scheduler) {
        this(dsl, configs, configService, states, revisions, pairs, activation, scheduler,
                OperatorJournal.none(), "operator", RunningCoveragePasses.none());
    }

    /**
     * С операторским журналом (OPS-12).
     *
     * <p>Журнал принимается портом, а не строится здесь, по той же причине, по
     * которой им принимается всё остальное: пишут в него две стороны с
     * противоположными обязанностями — эта поверхность, не держащая лока
     * потока, и такт, держащий его, — и обе передают собственный
     * {@link DSLContext}.
     *
     * @param actor единственная учётная запись поверхности (D128). Аудитом не
     *              является: ролей нет, и поле поэтому вырождено — но «кто
     *              заменил документ» и «кто запустил поток» не отвечалось до
     *              сих пор вообще ничем
     */
    public FlowLifecycleService(
            DSLContext dsl,
            FlowConfigRepository configs,
            FlowConfigService configService,
            FlowStateRepository states,
            FlowConfigRevisionRepository revisions,
            EntityPairRepository pairs,
            FlowActivation activation,
            FlowJobScheduler scheduler,
            OperatorJournal journal,
            String actor) {
        this(dsl, configs, configService, states, revisions, pairs, activation, scheduler,
                journal, actor, RunningCoveragePasses.none());
    }

    /**
     * С портом идущих перечислений покрытия (D146, FAPI-3.5).
     *
     * <p>Значение по умолчанию у предыдущей перегрузки — «ничто не идёт», и это
     * не послабление: развёртывание без способности покрытия отказывает по
     * одной причине, ровно как отказывало до неё.
     */
    public FlowLifecycleService(
            DSLContext dsl,
            FlowConfigRepository configs,
            FlowConfigService configService,
            FlowStateRepository states,
            FlowConfigRevisionRepository revisions,
            EntityPairRepository pairs,
            FlowActivation activation,
            FlowJobScheduler scheduler,
            OperatorJournal journal,
            String actor,
            RunningCoveragePasses coveragePasses) {
        this.coveragePasses = Objects.requireNonNull(coveragePasses, "coveragePasses");
        this.journal = Objects.requireNonNull(journal, "journal");
        this.actor = Objects.requireNonNull(actor, "actor");
        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.configs = Objects.requireNonNull(configs, "configs");
        this.configService = Objects.requireNonNull(configService, "configService");
        this.states = Objects.requireNonNull(states, "states");
        this.revisions = Objects.requireNonNull(revisions, "revisions");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
        this.activation = Objects.requireNonNull(activation, "activation");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
    }

    /**
     * Заводит поток: строка, ключ advisory lock из последовательности (D120),
     * остановленное состояние, конфигурации нет (FAPI-2).
     *
     * <p><b>Не идемпотентно, и это записано, а не забыто.</b> Идентификатор
     * выдаёт сервер, поэтому повтор после сетевого таймаута создаёт второй
     * поток, о котором вызывающий не знает. Такой поток убирается удалением
     * (FAPI-9): за ним не стоит ни конфигурации, ни пар, — и без этого
     * осиротевшую строку нечем было бы убрать, кроме сырого SQL.
     */
    public FlowAdminOutcome create() {
        UUID flowId = UUID.randomUUID();
        // Строка и запись о ней — одна транзакция, как и сохранение
        // конфигурации с его записью: поток, заведённый без записи в журнале,
        // — это поток, про который журнал говорит, что его никто не заводил
        // (D132). Поэтому же FlowRepository строится здесь, а не принимается
        // проводкой: он обязан идти по соединению этой транзакции, а не по
        // пулу.
        dsl.transaction(configuration -> {
            DSLContext tx = DSL.using(configuration);
            new FlowRepository(tx).create(flowId);
            journal.record(tx, flowId, JournalAction.FLOW_CREATED, actor, null);
        });
        LOG.info("Flow {} created: stopped, unconfigured, nothing scheduled", flowId);
        return new FlowAdminOutcome.Created(flowId);
    }

    /**
     * Подаёт документ потоку — через тот же валидирующий путь сохранения, что и
     * всегда (D11), и только остановленному потоку (FAPI-3, Р4).
     *
     * <p><b>Шлюз «только остановленный» живёт здесь, а не внутри
     * {@link FlowConfigService}.</b> Иначе {@code flow-config} — слой под этим —
     * должен был бы читать колонку, которую вводит слой над ним. Обхода при
     * этом не возникает: активация документа не сохраняет, так что путь
     * сохранения ровно один, и он проходит отсюда.
     *
     * <p><b>Версию читает служба, а не вызывающий</b> (Р5). Предусловие версии
     * не входит в контракт запроса: обычная подача документа никогда не
     * отклоняется из-за устаревшего чтения. Отклоняется только настоящая гонка
     * — два сохранения, второе из которых началось до фиксации первого, — и
     * молча разрешить её нельзя, иначе один из документов исчезнет, не оставив
     * следа (FAPI-7).
     *
     * <p>Запись в историю ложится в ту же единицу работы, что и сохранение
     * (FAPI-8): версия, существующая без своей записи в истории, неотличима от
     * версии, чей документ вернуть нельзя.
     */
    public FlowAdminOutcome saveConfiguration(UUID flowId, JsonNode document) {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(document, "document");

        try {
            return dsl.transactionResult(configuration -> {
                DSLContext tx = DSL.using(configuration);

                FlowState state = states.find(tx, flowId).orElse(null);
                if (state == null) {
                    return new FlowAdminOutcome.UnknownFlow(flowId);
                }
                if (state == FlowState.ACTIVE) {
                    return new FlowAdminOutcome.FlowIsActive(flowId);
                }
                // Вторая причина отказа, и проверяется она в той же транзакции,
                // что и первая: прочитанное по другому соединению относилось бы
                // к другому моменту, а между двумя моментами помещается отмена
                // (D146, FAPI-3.5).
                List<RunningCoveragePass> enumerating = coveragePasses.of(tx, flowId);
                if (!enumerating.isEmpty()) {
                    return new FlowAdminOutcome.CoverageEnumerationInProgress(flowId, enumerating);
                }

                long version = configs.versionOf(tx, flowId).orElse(0L);
                return switch (configService.save(tx, flowId, document, version)) {
                    case FlowConfigSaveResult.Saved saved -> {
                        refuseIfTheFlowWasStartedMeanwhile(tx, flowId);
                        revisions.record(tx, flowId, saved.version(), document);
                        LOG.info("Flow {} configured at version {}", flowId, saved.version());
                        // Внутри той же транзакции, что и сама запись: журнал
                        // без документа и документ без журнала — два разных
                        // ответа на «что произошло», и расходиться им не на чем.
                        journal.record(tx, flowId, JournalAction.CONFIGURATION_REPLACED, actor,
                                "version " + saved.version());
                        yield new FlowAdminOutcome.ConfigurationSaved(saved.version());
                    }
                    case FlowConfigSaveResult.Rejected rejected ->
                            new FlowAdminOutcome.DocumentRejected(rejected.violations());
                    case FlowConfigSaveResult.VersionConflict conflict ->
                            new FlowAdminOutcome.ConcurrentSave(conflict.currentVersion());
                    // Прочитанное состояние доказывает, что строка была; исчезнуть
                    // между двумя запросами одной транзакции она не может.
                    case FlowConfigSaveResult.UnknownFlow unknown -> throw new IllegalStateException(
                            "Flow " + unknown.flowId() + " vanished inside the transaction that read its state");
                };
            });
        } catch (FlowStartedMeanwhile started) {
            return new FlowAdminOutcome.FlowIsActive(started.flowId);
        }
    }

    /**
     * Перечитывает состояние потока <em>после</em> записи документа и
     * откатывает сохранение, если поток тем временем запустили (Р4, D127).
     *
     * <p><b>Проверка в начале транзакции — наблюдение, а не решение.</b> Между
     * ней и фиксацией документа лежит вся валидация, и в это окно помещается
     * целый запуск: параллельный {@code start} успевал бы записать
     * {@code ACTIVE} и поставить задания в расписание, а документ доставался бы
     * уже <em>работающему</em> потоку — следующий такт перечитал бы его посреди
     * backfill.
     *
     * <p>Закрывается перечитыванием после записи, а не блокировкой строки в
     * начале. Блокировка развернула бы два одновременных сохранения в очередь,
     * и проигравшее, дождавшись своей очереди, прочитало бы уже новую версию и
     * спокойно затёрло чужой документ, — тогда как FAPI-7 требует ровно
     * обратного: отклонить его с указанием на состоявшуюся запись. А запись
     * документа уже держит блокировку строки {@code flow} до конца этой
     * транзакции, поэтому после неё никакой {@code start} не может изменить
     * состояние — прочитанное здесь значение и есть то, с которым транзакция
     * зафиксируется.
     *
     * <p>Отказ поднимается исключением, потому что откатить нужно и запись
     * документа: вернуть исход отсюда значило бы зафиксировать документ и
     * сообщить, что его не приняли.
     */
    private void refuseIfTheFlowWasStartedMeanwhile(DSLContext tx, UUID flowId) {
        if (states.find(tx, flowId).orElse(FlowState.STOPPED) == FlowState.ACTIVE) {
            LOG.error("Refusing to configure flow {}: it was started while the document was validated",
                    flowId);
            throw new FlowStartedMeanwhile(flowId);
        }
    }

    /** Откат сохранения, у которого поток запустили между проверкой и записью. */
    private static final class FlowStartedMeanwhile extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final UUID flowId;

        private FlowStartedMeanwhile(UUID flowId) {
            super("Flow " + flowId + " became active while its document was being validated", null,
                    false, false);
            this.flowId = flowId;
        }
    }

    /**
     * Проверяет документ тем же валидирующим путём, что и сохранение, и ничего
     * не сохраняет (FAPI-13, Р4). Возвращает те же нарушения, что дало бы
     * сохранение — этот метод не заводит собственной, более слабой копии правил.
     *
     * <p><b>Доступна для потока в любом состоянии, включая активный</b>
     * (FAPI-13.3): проверка ничего не меняет, а запрет проверять документ
     * работающего потока лишил бы смысла последовательность «остановить —
     * заменить — запустить» (D127), в которой документ готовят заранее.
     *
     * <p>Не берёт advisory lock потока и не открывает транзакции: единственное
     * чтение — есть ли такой поток, — а сама проверка не трогает базу вовсе.
     */
    public FlowAdminOutcome validateConfiguration(UUID flowId, JsonNode document) {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(document, "document");

        if (states.find(dsl, flowId).isEmpty()) {
            return new FlowAdminOutcome.UnknownFlow(flowId);
        }
        List<ConfigViolation> violations = configService.validate(flowId, document);
        return violations.isEmpty()
                ? new FlowAdminOutcome.DocumentValid()
                : new FlowAdminOutcome.DocumentRejected(violations);
    }

    /**
     * Переводит поток в активное состояние: отказ потоку без конфигурации,
     * иначе запись желаемого состояния и активация (FAPI-4).
     *
     * <p><b>Состояние пишется раньше постановки в расписание</b>, и порядок
     * выбран ради того, что остаётся после падения между ними. В этом порядке
     * остаётся «желаемое {@code ACTIVE} при пустом расписании» — поток, который
     * попросили работать и который не работает; это видно при чтении (FAPI-5.2)
     * и чинится повторным запуском (FAPI-4.3). В обратном порядке осталось бы
     * «желаемое {@code STOPPED} при поставленных заданиях» — поток, который
     * говорит, что остановлен, и продолжает работать.
     *
     * <p>Поэтому же отказ активации (необслуживаемый коннектор, недоступная
     * система) оставляет желаемое состояние активным: оператор попросил поток
     * работать, поток не работает, и расхождение — это правда, а не дефект
     * записи. Повторный запрос выполняет шаги активации заново.
     *
     * <p><b>Два отказа из этого правила исключены</b> (FAPI-4.5): активация,
     * не нашедшая конфигурации, и активация, не нашедшая потока. Оба означают,
     * что предусловие, проверенное транзакцией выше, перестало выполняться
     * между ней и активацией, — и для первого FAPI-4.4 прямо требует, чтобы
     * состояние осталось {@code STOPPED}. Поток, помеченный {@code ACTIVE} и не
     * имеющий конфигурации, не отличался бы от активированного не полностью и
     * «чинился» бы повторным запуском, который помочь не может.
     */
    public FlowAdminOutcome start(UUID flowId) {
        Objects.requireNonNull(flowId, "flowId");

        // Проверка конфигурации и запись состояния — одна транзакция под
        // блокировкой строки потока, той же, которую берёт подача документа:
        // иначе «настроен» и «переведён в ACTIVE» — два наблюдения с окном
        // между ними, а в это окно помещается замена документа. Активация
        // остаётся снаружи: она ходит в обе внешние системы, и держать
        // блокировку строки на время сетевых обращений означало бы, что
        // недоступная система блокирует ещё и сохранение конфигурации.
        FlowAdminOutcome refusal;
        try {
            refusal = dsl.transactionResult(configuration -> {
                DSLContext tx = DSL.using(configuration);
                if (states.findForUpdate(tx, flowId).isEmpty()) {
                    return new FlowAdminOutcome.UnknownFlow(flowId);
                }
                if (!configs.hasConfiguration(tx, flowId)) {
                    LOG.error("Refusing to start flow {}: it has no stored configuration", flowId);
                    return new FlowAdminOutcome.NotConfigured(flowId);
                }
                states.transitionTo(tx, flowId, FlowState.ACTIVE);
                return null;
            });
        } catch (ConcurrentFlowStateChangeException e) {
            return new FlowAdminOutcome.ConcurrentStateChange(flowId, e.expected());
        }
        if (refusal != null) {
            return refusal;
        }

        return switch (activation.activate(flowId)) {
            case FlowActivationResult.Activated activated -> {
                journal.record(dsl, flowId, JournalAction.FLOW_STARTED, actor,
                        "version " + activated.configVersion());
                yield new FlowAdminOutcome.Started(activated.configVersion(), activated.scheduled());
            }
            // Оба отказа означают, что предусловие, проверенное строкой выше,
            // перестало выполняться между транзакцией и активацией — документ
            // сняли, поток удалили, — и оба обязаны вернуть желаемое
            // состояние: FAPI-4.4 требует, чтобы после отказа в запуске
            // ненастроенного потока состояние осталось STOPPED, а поток,
            // помеченный ACTIVE и не имеющий конфигурации, был бы неотличим от
            // активированного не полностью и чинился бы повтором запуска,
            // который не может помочь.
            //
            // Прочие отказы состояние не откатывают, и это не пропуск:
            // необслуживаемый коннектор и недоступная система — это «оператор
            // попросил поток работать, поток не работает», и расхождение
            // желаемого с расписанием тут правда, а не дефект записи (FAPI-5.2).
            case FlowActivationResult.NotConfigured ignored -> {
                stopDesiredState(flowId);
                yield new FlowAdminOutcome.NotConfigured(flowId);
            }
            case FlowActivationResult.UnknownFlow ignored -> {
                stopDesiredState(flowId);
                yield new FlowAdminOutcome.UnknownFlow(flowId);
            }
            case FlowActivationResult.UnservedConnector unserved ->
                    new FlowAdminOutcome.UnservedConnector(unserved.side(), unserved.connector());
            case FlowActivationResult.SystemUnavailable unavailable ->
                    new FlowAdminOutcome.SystemUnavailable(
                            unavailable.side(), unavailable.connector(), unavailable.reason());
        };
    }

    /**
     * Возвращает желаемое состояние в {@code STOPPED} после отказа активации,
     * который обязан оставить поток остановленным.
     *
     * <p>Молча переживает исчезновение потока и проигранную гонку: и то и
     * другое означает, что состояние уже не наше, а отказ, который сейчас
     * вернётся вызывающему, называет причину точнее, чем сказала бы неудача
     * этого отката.
     */
    private void stopDesiredState(UUID flowId) {
        try {
            states.transitionTo(dsl, flowId, FlowState.STOPPED);
        } catch (UnknownFlowException | ConcurrentFlowStateChangeException e) {
            LOG.warn("Flow {} could not be returned to STOPPED after a refused activation", flowId, e);
        }
    }

    /**
     * Задаёт, меняет или снимает отображаемое имя потока (FAPI-18).
     *
     * <p><b>Выполняется при любом желаемом состоянии потока, включая
     * активное.</b> Имя не входит в конфигурационный документ и потому не
     * подчиняется правилу «остановить → заменить → запустить» (D127): правят
     * имя ровно тогда, когда потоков стало много и оператор в них путается, а
     * это чаще всего на ходу.
     *
     * <p><b>Advisory lock потока не берётся</b> — четвёртое названное
     * исключение из D34, в одном ряду с сохранением конфигурации, активацией,
     * записью в реестр личностей и в словарь перечислений. Довод тот же, что и
     * у первых двух: лок удерживается на время целого задания, и
     * переименование, взявшее его, ждало бы окончания идущего цикла опроса.
     * Проверяется тестом {@code RenameTakesNoFlowLockTest}.
     *
     * <p><b>Уникальность держит индекс, а не проверка перед записью.</b>
     * Прочитанное «такого имени нет» устаревает сразу после чтения, и в окно
     * между ним и записью помещается чужое переименование; отказ приходит
     * оттуда, откуда его нельзя обойти. Там же живёт и нормализация сравнения
     * (обрезка краёв, регистр, NFC) — второе её написание разошлось бы с первым
     * молча.
     *
     * @param name имя, каким его набрали, или {@code null}, чтобы снять
     */
    public FlowAdminOutcome rename(UUID flowId, String name) {
        Objects.requireNonNull(flowId, "flowId");

        if (name != null && name.isBlank()) {
            // Пустая строка — не «снять имя»: снятие приходит null, чтобы
            // «снимаю» и «ошибся при вводе» не были одним запросом (FAPI-17).
            //
            // Ранний и внятный отказ, а не второе место, где правило объявлено:
            // держит его ограничение flow_name_is_not_blank, и держит строго
            // строже — что и ловится ниже, в разборе отказа базы.
            return new FlowAdminOutcome.FlowNameUnusable(flowId,
                    "a name that is blank once trimmed is not a name; send no name at all to clear it");
        }
        if (name != null && name.length() > MAX_NAME_LENGTH) {
            return new FlowAdminOutcome.FlowNameUnusable(flowId,
                    "a name longer than " + MAX_NAME_LENGTH + " characters is not accepted");
        }

        try {
            return dsl.transactionResult(configuration -> {
                DSLContext tx = DSL.using(configuration);
                // Блокировка строки — ради записи в журнале, а не ради самой
                // записи имени: прежнее имя, прочитанное без неё, может
                // оказаться именем, которое поток уже не носит, и лента назвала
                // бы переход между двумя именами, которого не было.
                if (states.findForUpdate(tx, flowId).isEmpty()) {
                    return new FlowAdminOutcome.UnknownFlow(flowId);
                }
                String previous = states.nameOf(tx, flowId).orElse(null);
                states.rename(tx, flowId, name);
                // В той же единице работы, что и сама запись: переименование —
                // единственное действие, после которого прежние строки журнала
                // ссылаются на имя, которого больше нет, и запись, разошедшаяся
                // с колонкой, связывала бы два имени, из которых одно никогда
                // не носилось (OPS-12.4).
                journal.record(tx, flowId, JournalAction.FLOW_RENAMED, actor,
                        nameOrNothing(previous) + " -> " + nameOrNothing(name));
                LOG.info("Flow {} renamed from {} to {}", flowId,
                        nameOrNothing(previous), nameOrNothing(name));
                return new FlowAdminOutcome.Renamed(flowId, previous, name);
            });
        } catch (DataAccessException e) {
            if (name != null
                    && FLOW_NAME_INDEX.equals(violatedConstraint(e, UNIQUE_VIOLATION, ""))) {
                LOG.error("Refusing to rename flow {}: another flow of this deployment is already"
                        + " named that, compared with edges trimmed, case ignored and NFC applied",
                        flowId);
                return new FlowAdminOutcome.FlowNameTaken(flowId, name);
            }
            if (name != null
                    && FLOW_NAME_IS_NOT_BLANK.equals(violatedConstraint(e, CHECK_VIOLATION, ""))) {
                // Зазор между двумя написаниями одного правила — и он закрыт
                // здесь, а не ослаблением схемы: слабая схема пропускает строку,
                // на которой чтение валит весь перечень потоков.
                LOG.error("Refusing to rename flow {}: the schema does not accept a name made"
                        + " entirely of whitespace and control characters", flowId);
                return new FlowAdminOutcome.FlowNameUnusable(flowId,
                        "a name made entirely of whitespace or control characters is not a name;"
                                + " send no name at all to clear it");
            }
            throw e;
        }
    }

    /** Имя для строки журнала, или заметное «имени не было». */
    private static String nameOrNothing(String name) {
        return name == null ? "(unnamed)" : "'" + name + "'";
    }

    /**
     * Останавливает поток: сначала снятие всех заданий с расписания, затем
     * запись состояния (FAPI-4.2).
     *
     * <p>Порядок — зеркало запуска и выбран по тому же признаку: падение между
     * шагами оставляет «желаемое {@code ACTIVE} при пустом расписании», то есть
     * поток, который ничего не делает и виден как недоактивированный, а не
     * поток, помеченный остановленным и продолжающий работать.
     *
     * <p>Такт, выполняющийся прямо сейчас, доигрывает по документу, который
     * прочитал в своём начале, и не перечитывает его (FAPI-3.4). Ждать его
     * завершения поверхность не будет: это сделало бы остановку зависящей от
     * того, попал ли оператор между тактами, чего F12 не допускает.
     */
    public FlowAdminOutcome stop(UUID flowId) {
        Objects.requireNonNull(flowId, "flowId");
        if (states.find(dsl, flowId).isEmpty()) {
            return new FlowAdminOutcome.UnknownFlow(flowId);
        }
        activation.deactivate(flowId);
        try {
            // Переход и запись о нём — одна транзакция: журнал отвечает на
            // «кто это сделал и как поехало желаемое состояние» (D132), и
            // переход без записи оставляет остановку без автора. Снятие с
            // расписания остаётся снаружи и раньше — оно не откатывается, и
            // порядок выбран в FAPI-4.2 по тому, что остаётся после падения.
            dsl.transaction(configuration -> {
                DSLContext tx = DSL.using(configuration);
                states.transitionTo(tx, flowId, FlowState.STOPPED);
                journal.record(tx, flowId, JournalAction.FLOW_STOPPED, actor, null);
            });
        } catch (ConcurrentFlowStateChangeException e) {
            // Именно тот случай, на который ссылается FAPI-4.3: вызывающий не
            // дождался ответа и повторил запрос. Отказ, а не тихий успех, —
            // переход, принятый поверх чужого, означал бы, что один из двух
            // запросов исчез; но и не 500: запрошенное состояние достигнуто,
            // повтор этого запроса увидит уже остановленный поток и завершится
            // успехом.
            return new FlowAdminOutcome.ConcurrentStateChange(flowId, e.expected());
        }
        return new FlowAdminOutcome.Stopped(flowId);
    }

    /**
     * Удаляет поток, за которым не стоит ни одного факта синхронизации: нет
     * сохранённой конфигурации и нет ни одной строки {@code entity_pair}
     * (FAPI-9).
     *
     * <p>Проверка идёт по обоим условиям, а не только по отсутствию документа,
     * — на случай потока, у которого документ убрали в обход поверхности.
     * Удаление настроенного или работавшего потока не поставляется и
     * переизобретаться не должно: {@code entity_pair} — единственная запись о
     * том, что с чем спарено, и из двух систем она не восстанавливается (F13).
     *
     * <p>Задания снимаются с расписания до удаления строки. У потока без
     * конфигурации их быть не может — запуск требует документа, — но строка
     * расписания, пережившая свой поток, поднимала бы {@code
     * UnknownFlowException} на каждом такте, и убрать её было бы уже нечем.
     */
    public FlowAdminOutcome delete(UUID flowId) {
        Objects.requireNonNull(flowId, "flowId");
        if (states.find(dsl, flowId).isEmpty()) {
            return new FlowAdminOutcome.UnknownFlow(flowId);
        }
        boolean configured = configs.hasConfiguration(dsl, flowId);
        boolean paired = pairs.existsForFlow(dsl, flowId);
        if (configured || paired) {
            LOG.error("Refusing to delete flow {}: configured={}, paired={}", flowId, configured, paired);
            return new FlowAdminOutcome.FlowCarriesSyncFacts(flowId, configured, paired);
        }
        activation.deactivate(flowId);
        try {
            dsl.deleteFrom(FLOW).where(FLOW.ID.eq(flowId)).execute();
        } catch (DataAccessException e) {
            String constraint = foreignKeyViolation(e);
            if (constraint == null) {
                throw e;
            }
            // Проверка выше знает про две таблицы, а на flow(id) ссылаются ещё
            // load_progress, revision_replay_progress, pending_operation и
            // link_attachment — и будет ссылаться то, чего сегодня нет.
            // Перечислять их здесь означало бы заводить список, который
            // расходится с базой в тот день, когда его забудут пополнить;
            // внешний ключ такого списка не ведёт. Он и отвечает — названной
            // причиной, а не нарушением ограничения, дошедшим до вызывающего
            // пятисотым кодом, чего FAPI-9 требует избежать.
            LOG.error("Refusing to delete flow {}: {} still references it", flowId, constraint);
            return new FlowAdminOutcome.FlowStillReferenced(flowId, constraint);
        }
        LOG.info("Flow {} deleted: it carried no configuration and no pair", flowId);
        // Не записывается: строка журнала ссылается на поток и уходит вместе с
        // ним по ON DELETE CASCADE, так что запись была бы удалена той же
        // операцией, которую она описывает.
        return new FlowAdminOutcome.Deleted(flowId);
    }

    /**
     * Есть ли такой поток — вопрос, который задаётся, когда ответ на него и
     * есть всё нужное.
     *
     * <p>Отдельно от {@link #find}, потому что сводка стоит чтения строки
     * потока и по обращению к планировщику на каждый вид задания: путь,
     * которому надо лишь отличить «нет такого потока» от «нет такой версии
     * документа», платил бы за неё целиком и выбрасывал.
     */
    public boolean exists(UUID flowId) {
        Objects.requireNonNull(flowId, "flowId");
        return states.find(dsl, flowId).isPresent();
    }

    /** Поток, каким его читает оператор (FAPI-5), или пусто, если его нет. */
    public Optional<FlowSummary> find(UUID flowId) {
        Objects.requireNonNull(flowId, "flowId");
        return states.find(dsl, flowId).map(state -> summaryOf(flowId, state));
    }

    /**
     * Все потоки развёртывания.
     *
     * <p>Строка потока читается один раз на поток: перечисление отдаёт
     * состояние вместе с идентификатором, а наличие конфигурации и её версия
     * приходят одним чтением тех же двух колонок той же строки.
     *
     * <p>Расписание при этом читается по видам заданий, и это не остаток
     * недоделанной оптимизации. Оно живёт в таблице планировщика, адресуется
     * парой (поток, вид задания), и спрашивается через API самого db-scheduler.
     * Один запрос на поток означал бы {@code select … from scheduled_tasks
     * where task_instance like …} — то есть собственный SQL по внутренней
     * таблице планировщика и предположение о том, как он составляет
     * идентификатор экземпляра. Цена — несколько чтений по первичному ключу на
     * поток, а потоков в развёртывании единицы.
     */
    public List<FlowSummary> findAll() {
        List<FlowSummary> summaries = new ArrayList<>();
        states.allFlows(dsl).forEach((flowId, state) -> summaries.add(summaryOf(flowId, state)));
        return List.copyOf(summaries);
    }

    /** Сохранённый документ потока как есть, вместе с его версией (FAPI-5.3). */
    public Optional<StoredFlowConfig> configurationOf(UUID flowId) {
        Objects.requireNonNull(flowId, "flowId");
        return configs.find(dsl, flowId);
    }

    /** Версии документа этого потока, от новой к старой (FAPI-8). */
    public List<FlowConfigRevisionSummary> revisionsOf(UUID flowId) {
        Objects.requireNonNull(flowId, "flowId");
        return revisions.versionsOf(dsl, flowId);
    }

    /** Документ этого потока в этой версии — то, чем перезаписанный документ возвращается (FAPI-8.1). */
    public Optional<FlowConfigRevision> revision(UUID flowId, long version) {
        Objects.requireNonNull(flowId, "flowId");
        return revisions.find(dsl, flowId, version);
    }

    /**
     * Имя нарушенного внешнего ключа, или {@code null}, если отказ базы был не
     * об этом.
     *
     * <p>По коду состояния SQL, а не по тексту сообщения: {@code 23503} —
     * стандартное {@code foreign_key_violation}, тогда как текст выбирает
     * сервер и его локаль.
     */
    private static String foreignKeyViolation(DataAccessException e) {
        return violatedConstraint(e, FOREIGN_KEY_VIOLATION, "a foreign key");
    }

    /**
     * Имя ограничения, нарушенного отказом с этим кодом состояния SQL, или
     * {@code null}, если отказ базы был не об этом.
     *
     * <p>По коду состояния, а не по тексту сообщения: {@code 23503} и {@code
     * 23505} стандартны, тогда как текст выбирает сервер и его локаль.
     */
    private static String violatedConstraint(
            DataAccessException e, String sqlState, String unnamed) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sqlState.equals(sql.getSQLState())) {
                return constraintNameOf(sql, unnamed);
            }
        }
        return null;
    }

    private static String constraintNameOf(SQLException sql, String unnamed) {
        if (sql instanceof PSQLException postgres && postgres.getServerErrorMessage() != null) {
            String constraint = postgres.getServerErrorMessage().getConstraint();
            if (constraint != null) {
                return constraint;
            }
        }
        return unnamed;
    }

    private FlowSummary summaryOf(UUID flowId, FlowState state) {
        List<ScheduledJob> schedule = new ArrayList<>();
        for (FlowJobKind kind : FlowJobKind.values()) {
            scheduler.scheduled(flowId, kind)
                    .ifPresent(job -> schedule.add(new ScheduledJob(
                            kind, job.nextExecution(), job.failuresInARow(), job.lastFailureAt())));
        }
        // Наличие документа и его версия — две колонки одной строки, и берутся
        // одним чтением: спрошенные по отдельности, они к тому же могли бы
        // разойтись, показав документ версии, которой уже нет.
        StoredConfigState config = configs.stateOf(dsl, flowId);
        // Имя дочитывается по потоку, как и наличие документа: строк потока в
        // развёртывании единицы, а одним запросом с перечислением его взять
        // нельзя — перечисление отдаёт состояние и читается ещё и словарём
        // перечислений, которому имя не нужно.
        return new FlowSummary(flowId, states.nameOf(dsl, flowId).orElse(null), state,
                config.present(), config.version(), schedule);
    }
}
