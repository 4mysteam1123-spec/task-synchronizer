package org.tasksyncronizer.core.flowadmin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.activation.FlowActivation;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycleSections;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.type;

/**
 * Служба жизненного цикла потока: создание, подача документа, запуск,
 * остановка, чтение и узкое удаление (FAPI-2…FAPI-5, FAPI-7, FAPI-8, FAPI-9).
 *
 * <p>Ядро поверхности, а не сама поверхность: HTTP здесь нет, потому что ни
 * одно из проверяемых свойств не относится к транспорту.
 */
class FlowLifecycleServiceTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OWN = "sferaTasks";
    private static final String EXTERNAL = "someTracker";

    private DSLContext dsl;
    private FlowJobScheduler scheduler;
    private FlowLifecycleService flows;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        scheduler = FlowJobScheduler.create(dataSource(), new EnumMap<>(FlowJobKind.class));
        flows = lifecycleOver(aConnector(), aConnector());
    }

    @AfterEach
    void clearSchedules() {
        scheduler.close();
        dsl.execute("delete from scheduled_tasks");
    }

    @Test
    @DisplayName("FAPI-2.1: созданный поток существует и не работает")
    void aCreatedFlowExistsAndDoesNothing() {
        UUID flowId = created();

        assertThat(flows.find(flowId))
                .hasValueSatisfying(summary -> {
                    assertThat(summary.flowId()).isEqualTo(flowId);
                    assertThat(summary.desiredState()).isEqualTo(FlowState.STOPPED);
                    assertThat(summary.configured()).isFalse();
                    assertThat(summary.configVersion()).isZero();
                    assertThat(summary.schedule()).isEmpty();
                });
    }

    @Test
    @DisplayName("FAPI-2.2: повторный запрос создаёт второй поток")
    void aRepeatedCreationCreatesASecondFlow() {
        UUID first = created();
        UUID second = created();

        assertThat(second)
                .as("создание потока не идемпотентно: идентификатор выдаёт сервер, и не дошедший"
                        + " ответ оставляет поток, о котором вызывающий не знает")
                .isNotEqualTo(first);
        assertThat(flows.findAll()).extracting(FlowSummary::flowId).contains(first, second);
    }

    @Test
    @DisplayName("FAPI-3.1: документ, поданный остановленному потоку, принят, версия продвинулась")
    void aDocumentGivenToAStoppedFlowIsSavedAndItsVersionAdvances() {
        UUID flowId = created();

        FlowAdminOutcome outcome = flows.saveConfiguration(flowId, document(validDocument()));

        assertThat(outcome)
                .asInstanceOf(type(FlowAdminOutcome.ConfigurationSaved.class))
                .satisfies(saved -> assertThat(saved.version()).isEqualTo(1L));
        assertThat(flows.configurationOf(flowId))
                .hasValueSatisfying(stored -> {
                    assertThat(stored.version()).isEqualTo(1L);
                    assertThat(stored.document()).isEqualTo(document(validDocument()));
                });
    }

    @Test
    @DisplayName("FAPI-3.2: документ, поданный активному потоку, отклонён, ничего не изменилось")
    void aDocumentGivenToAnActiveFlowIsRefusedAndChangesNothing() {
        UUID flowId = configuredAndStarted();
        JsonNode before = flows.configurationOf(flowId).orElseThrow().document();

        FlowAdminOutcome outcome = flows.saveConfiguration(flowId, document(otherDocument()));

        assertThat(outcome)
                .asInstanceOf(type(FlowAdminOutcome.FlowIsActive.class))
                .satisfies(refusal -> assertThat(refusal.reason()).isEqualTo("FLOW_IS_ACTIVE"));
        assertThat(flows.configurationOf(flowId))
                .hasValueSatisfying(stored -> {
                    assertThat(stored.document()).isEqualTo(before);
                    assertThat(stored.version()).isEqualTo(1L);
                });
    }

    @Test
    @DisplayName("FAPI-3.3: отказ валидации перечисляет все нарушения")
    void aRejectedDocumentIsNotStoredAndCarriesEveryViolation() {
        UUID flowId = created();

        FlowAdminOutcome outcome = flows.saveConfiguration(flowId, document("""
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker", "own": true}},
                 "selections": {"task": {"skopes": []}}}"""));

        assertThat(outcome)
                .asInstanceOf(type(FlowAdminOutcome.DocumentRejected.class))
                .satisfies(rejected -> {
                    assertThat(rejected.reason()).isEqualTo("DOCUMENT_REJECTED");
                    assertThat(rejected.violations())
                            .as("автор документа иначе исправляет по одному нарушению за круг,"
                                    + " а каждый круг есть отдельная подача документа")
                            .hasSizeGreaterThanOrEqualTo(2);
                });
        assertThat(flows.configurationOf(flowId)).isEmpty();
    }

    @Test
    @DisplayName("FAPI-8.2: отклонённый документ историю не пополняет")
    void aRejectedDocumentDoesNotReachTheHistory() {
        UUID flowId = created();

        flows.saveConfiguration(flowId, document("{\"selections\": {}}"));

        assertThat(flows.revisionsOf(flowId))
                .as("в историю попадает одно событие — принятое сохранение; отклонённого документа"
                        + " не было")
                .isEmpty();
    }

    @Test
    @DisplayName("FAPI-8.1: перезаписанный документ читается по версии и подаётся снова")
    void anOverwrittenDocumentIsReadBackFromHistoryAndSubmittedAgain() {
        UUID flowId = created();
        flows.saveConfiguration(flowId, document(validDocument()));
        flows.saveConfiguration(flowId, document(otherDocument()));

        JsonNode recovered = flows.revision(flowId, 1L).orElseThrow().document();

        assertThat(recovered).isEqualTo(document(validDocument()));
        assertThat(flows.saveConfiguration(flowId, recovered))
                .asInstanceOf(type(FlowAdminOutcome.ConfigurationSaved.class))
                .satisfies(saved -> assertThat(saved.version()).isEqualTo(3L));
        assertThat(flows.revisionsOf(flowId))
                .extracting(FlowConfigRevisionSummary::version)
                .containsExactly(3L, 2L, 1L);
    }

    @Test
    @DisplayName("FAPI-4.1: поток с конфигурацией запущен")
    void aConfiguredFlowIsStarted() {
        UUID flowId = created();
        flows.saveConfiguration(flowId, document(validDocument()));

        FlowAdminOutcome outcome = flows.start(flowId);

        assertThat(outcome).isInstanceOf(FlowAdminOutcome.Started.class);
        assertThat(flows.find(flowId)).hasValueSatisfying(summary -> {
            assertThat(summary.desiredState()).isEqualTo(FlowState.ACTIVE);
            assertThat(summary.schedule()).extracting(ScheduledJob::kind)
                    .containsExactlyInAnyOrderElementsOf(
                            FlowActivation.scheduledKindsFor(document(validDocument())));
            assertThat(summary.schedule()).allSatisfy(job -> {
                assertThat(job.nextExecution()).isNotNull();
                assertThat(job.failuresInARow()).isZero();
                assertThat(job.lastFailureAt()).isNull();
            });
        });
    }

    /**
     * #90. «Такт падает каждый интервал» и «источник молчит» не двигают
     * watermark одинаково; различает их только счёт планировщика, и поток
     * отдаёт его в строке задания, прочитанной у планировщика (FAPI-5).
     */
    @Test
    @DisplayName("#90: падения задания подряд читаются в расписании потока")
    void aScheduledJobCarriesItsFailuresInARow() {
        UUID flowId = created();
        flows.saveConfiguration(flowId, document(validDocument()));
        flows.start(flowId);
        java.time.Instant failedAt = java.time.Instant.parse("2026-09-25T07:06:49Z");
        dsl.execute("update scheduled_tasks set consecutive_failures = 6, last_failure = ?::timestamptz"
                        + " where task_instance = ?",
                failedAt.toString(), flowId + ":" + FlowJobKind.POLL_MERGE_TICK.name());

        assertThat(flows.find(flowId)).hasValueSatisfying(summary ->
                assertThat(summary.schedule())
                        .filteredOn(job -> job.kind() == FlowJobKind.POLL_MERGE_TICK)
                        .singleElement()
                        .satisfies(job -> {
                            assertThat(job.failuresInARow()).isEqualTo(6);
                            assertThat(job.lastFailureAt()).isEqualTo(failedAt);
                        }));
    }

    @Test
    @DisplayName("FAPI-4.4: поток без конфигурации не запускается")
    void aFlowWithNoConfigurationIsNotStarted() {
        UUID flowId = created();

        FlowAdminOutcome outcome = flows.start(flowId);

        assertThat(outcome)
                .asInstanceOf(type(FlowAdminOutcome.NotConfigured.class))
                .satisfies(refusal -> assertThat(refusal.reason()).isEqualTo("FLOW_NOT_CONFIGURED"));
        assertThat(flows.find(flowId)).hasValueSatisfying(summary -> {
            assertThat(summary.desiredState()).isEqualTo(FlowState.STOPPED);
            assertThat(summary.schedule()).isEmpty();
        });
    }

    @Test
    @DisplayName("FAPI-4.2: остановленный поток ничего не забывает")
    void aStoppedFlowKeepsEverythingItHad() {
        UUID flowId = configuredAndStarted();

        FlowAdminOutcome outcome = flows.stop(flowId);

        assertThat(outcome).isInstanceOf(FlowAdminOutcome.Stopped.class);
        assertThat(flows.find(flowId)).hasValueSatisfying(summary -> {
            assertThat(summary.desiredState()).isEqualTo(FlowState.STOPPED);
            assertThat(summary.schedule()).isEmpty();
            assertThat(summary.configured()).isTrue();
            assertThat(summary.configVersion()).isEqualTo(1L);
        });
    }

    @Test
    @DisplayName("FAPI-4.3: повтор уже установленного состояния — успех")
    void askingForTheStateTheFlowIsAlreadyInSucceeds() {
        UUID flowId = configuredAndStarted();

        assertThat(flows.start(flowId))
                .as("вызывающий, не получивший ответа, обязан иметь право повторить запрос — и"
                        + " повторный запуск заново выполняет шаги активации, чем чинит поток,"
                        + " активированный не полностью")
                .isInstanceOf(FlowAdminOutcome.Started.class);
        assertThat(flows.find(flowId).orElseThrow().desiredState()).isEqualTo(FlowState.ACTIVE);

        flows.stop(flowId);
        assertThat(flows.stop(flowId)).isInstanceOf(FlowAdminOutcome.Stopped.class);
        assertThat(flows.find(flowId).orElseThrow().desiredState()).isEqualTo(FlowState.STOPPED);
    }

    @Test
    @DisplayName("FAPI-5.2: недоактивированный поток читается так, что расхождение видно")
    void aPartlyActivatedFlowShowsItsDesiredStateNextToAnEmptySchedule() {
        UUID flowId = configuredAndStarted();
        // Ровно то, что оставляет за собой падение между записью состояния и
        // постановкой заданий в расписание: активация не одна транзакция.
        for (FlowJobKind kind : FlowJobKind.values()) {
            scheduler.unschedule(flowId, kind);
        }

        assertThat(flows.find(flowId)).hasValueSatisfying(summary -> {
            assertThat(summary.desiredState())
                    .as("именно расхождение отличает поток, активированный не полностью, от"
                            + " остановленного намеренно")
                    .isEqualTo(FlowState.ACTIVE);
            assertThat(summary.schedule()).isEmpty();
        });
    }

    @Test
    @DisplayName("FAPI-5.3: у потока без конфигурации отдаётся признак её отсутствия")
    void aFlowWithNoConfigurationHasNoneRatherThanAnEmptyDocument() {
        UUID flowId = created();

        assertThat(flows.configurationOf(flowId)).isEmpty();
        assertThat(flows.find(flowId).orElseThrow().configured()).isFalse();
    }

    @Test
    @DisplayName("FAPI-9.1: удаляется поток, за которым не стоит ни одного факта")
    void aFlowWithNoConfigurationAndNoPairsIsDeleted() {
        UUID flowId = created();

        assertThat(flows.delete(flowId)).isInstanceOf(FlowAdminOutcome.Deleted.class);
        assertThat(flows.find(flowId)).isEmpty();
    }

    @Test
    @DisplayName("FAPI-9.2: настроенный поток не удаляется")
    void aConfiguredFlowIsNotDeleted() {
        UUID flowId = created();
        flows.saveConfiguration(flowId, document(validDocument()));

        FlowAdminOutcome outcome = flows.delete(flowId);

        assertThat(outcome)
                .asInstanceOf(type(FlowAdminOutcome.FlowCarriesSyncFacts.class))
                .satisfies(refusal -> {
                    assertThat(refusal.reason()).isEqualTo("FLOW_CARRIES_SYNC_FACTS");
                    assertThat(refusal.configured()).isTrue();
                    assertThat(refusal.paired()).isFalse();
                });
        assertThat(flows.find(flowId)).isPresent();
        assertThat(flows.configurationOf(flowId)).isPresent();
    }

    @Test
    @DisplayName("FAPI-9.2: поток, за которым есть пары, не удаляется")
    void aFlowCarryingPairsIsNotDeleted() {
        UUID flowId = created();
        new EntityPairRepository().createPending(dsl,
                new EntityPairIdentity(flowId, "task", null, "EXT-1"),
                Instant.parse("2026-09-02T10:00:00Z"));

        FlowAdminOutcome outcome = flows.delete(flowId);

        assertThat(outcome)
                .asInstanceOf(type(FlowAdminOutcome.FlowCarriesSyncFacts.class))
                .satisfies(refusal -> assertThat(refusal.paired()).isTrue());
        assertThat(flows.find(flowId))
                .as("entity_pair — единственная запись о том, что с чем спарено, и из двух систем"
                        + " она не восстанавливается (F13)")
                .isPresent();
    }

    @Test
    @DisplayName("FAPI-9.3: поток, за которым осталась строка прогресса, отказывает названной"
            + " причиной")
    void aFlowStillReferencedByProgressRowsIsRefusedByNameRatherThanByAConstraint() {
        UUID flowId = created();
        // Ровно то состояние, которое называет комментарий к самому методу:
        // документ у работавшего потока убрали в обход поверхности, а строки
        // его прогресса остались. Проверка по конфигурации и парам их не видит.
        dsl.execute("insert into load_progress"
            + " (flow_id, selection, side, scope, scope_descriptor, page_cursor)"
            + " values (?, 'task', 'B', 'default', '{}', null)", flowId);

        FlowAdminOutcome outcome = flows.delete(flowId);

        assertThat(outcome)
                .as("иначе внешний ключ доходит до вызывающего пятисотым кодом без поля reason —"
                        + " ровно тем сообщением вместо названной причины, которого требует"
                        + " избежать FAPI-9")
                .asInstanceOf(type(FlowAdminOutcome.FlowStillReferenced.class))
                .satisfies(refusal -> {
                    assertThat(refusal.reason()).isEqualTo("FLOW_STILL_REFERENCED");
                    assertThat(refusal.detail())
                            .as("названо ограничение, по которому находится держащая поток таблица")
                            .contains("load_progress");
                });
        assertThat(flows.find(flowId)).as("поток и его данные не затронуты").isPresent();
    }

    @Test
    @DisplayName("FAPI-5: перечень читает строку потока один раз на поток")
    void listingReadsEveryFlowOnceRatherThanRereadingItsState() {
        UUID first = created();
        UUID second = created();
        flows.saveConfiguration(second, document(validDocument()));

        // Таблица потоков общая для всего класса, поэтому утверждение о двух
        // заведённых здесь, а не обо всём её содержимом.
        assertThat(flows.findAll())
                .filteredOn(summary -> summary.flowId().equals(first) || summary.flowId().equals(second))
                .extracting(FlowSummary::flowId, FlowSummary::desiredState,
                        FlowSummary::configured, FlowSummary::configVersion)
                .as("состояние приходит перечислением, а наличие документа и его версия — одним"
                        + " чтением той же строки")
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(first, FlowState.STOPPED, false, 0L),
                        org.assertj.core.groups.Tuple.tuple(second, FlowState.STOPPED, true, 1L));
    }

    @Test
    @DisplayName("FAPI-13.1: документ, который сохранение приняло бы, проходит проверку без следа")
    void aDocumentSaveWouldAcceptPassesValidationLeavingNothingChanged() {
        UUID flowId = created();

        FlowAdminOutcome outcome = flows.validateConfiguration(flowId, document(validDocument()));

        assertThat(outcome).isInstanceOf(FlowAdminOutcome.DocumentValid.class);
        assertThat(flows.configurationOf(flowId)).as("проверка ничего не сохраняет").isEmpty();
        assertThat(flows.revisionsOf(flowId)).as("проверка не пополняет историю").isEmpty();
    }

    @Test
    @DisplayName("FAPI-13.2: документ, который сохранение отклонило бы, даёт все нарушения сразу")
    void aDocumentSaveWouldRejectReportsEveryViolationAndSavesNothing() {
        UUID flowId = created();

        FlowAdminOutcome outcome = flows.validateConfiguration(flowId, document("""
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker", "own": true}},
                 "selections": {"task": {"skopes": []}}}"""));

        assertThat(outcome)
                .asInstanceOf(type(FlowAdminOutcome.DocumentRejected.class))
                .satisfies(rejected -> assertThat(rejected.violations()).hasSizeGreaterThanOrEqualTo(2));
        assertThat(flows.configurationOf(flowId)).isEmpty();
    }

    @Test
    @DisplayName("Р4: правило SectionCheck ловится проверкой наравне со схемой")
    void aSectionCheckRuleIsCaughtByValidationJustAsItIsBySave() {
        UUID flowId = created();
        String documentWithABadDuration = """
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "selections": {"task": {}},
                 "deferredWork": {"ttl": "not-a-duration", "sweepInterval": "PT15M"}}""";

        FlowAdminOutcome fromValidate = flows.validateConfiguration(flowId, document(documentWithABadDuration));
        FlowAdminOutcome fromSave = flows.saveConfiguration(flowId, document(documentWithABadDuration));

        assertThat(fromValidate)
                .asInstanceOf(type(FlowAdminOutcome.DocumentRejected.class))
                .satisfies(rejected -> assertThat(rejected.violations())
                        .as("JSON Schema видит строку и не видит, что это не длительность — ловит"
                                + " только зарегистрированный рядом с секцией SectionCheck")
                        .extracting(ConfigViolation::source)
                        .contains(PairLifecycleSections.DEFERRED_WORK_KEY));
        assertThat(fromSave)
                .as("то же нарушение, что дало бы сохранение")
                .isInstanceOf(FlowAdminOutcome.DocumentRejected.class);
    }

    @Test
    @DisplayName("FAPI-13.3: проверка документа активного потока выполняется, поток продолжает работать")
    void validatingAnActiveFlowsDocumentRunsAndLeavesTheFlowRunning() {
        UUID flowId = configuredAndStarted();

        FlowAdminOutcome outcome = flows.validateConfiguration(flowId, document(otherDocument()));

        assertThat(outcome).isInstanceOf(FlowAdminOutcome.DocumentValid.class);
        assertThat(flows.find(flowId).orElseThrow().desiredState())
                .as("проверка не трогает состояние потока")
                .isEqualTo(FlowState.ACTIVE);
    }

    @Test
    @DisplayName("FAPI-4 / FAPI-5: поток, которого нет")
    void everyOperationOnAFlowThatDoesNotExistRefusesByName() {
        UUID absent = UUID.randomUUID();

        assertThat(flows.find(absent)).isEmpty();
        assertThat(flows.saveConfiguration(absent, document(validDocument())))
                .asInstanceOf(type(FlowAdminOutcome.UnknownFlow.class))
                .satisfies(refusal -> assertThat(refusal.reason()).isEqualTo("UNKNOWN_FLOW"));
        assertThat(flows.start(absent)).isInstanceOf(FlowAdminOutcome.UnknownFlow.class);
        assertThat(flows.stop(absent)).isInstanceOf(FlowAdminOutcome.UnknownFlow.class);
        assertThat(flows.delete(absent)).isInstanceOf(FlowAdminOutcome.UnknownFlow.class);
    }

    // ----------------------------------------------------------------- utils

    private UUID created() {
        FlowAdminOutcome outcome = flows.create();
        assertThat(outcome).isInstanceOf(FlowAdminOutcome.Created.class);
        return ((FlowAdminOutcome.Created) outcome).flowId();
    }

    private UUID configuredAndStarted() {
        UUID flowId = created();
        assertThat(flows.saveConfiguration(flowId, document(validDocument())))
                .isInstanceOf(FlowAdminOutcome.ConfigurationSaved.class);
        assertThat(flows.start(flowId)).isInstanceOf(FlowAdminOutcome.Started.class);
        return flowId;
    }

    private FlowLifecycleService lifecycleOver(Connector own, Connector external) {
        FlowConfigRepository configs = new FlowConfigRepository();
        FlowActivation activation = new FlowActivation(
                dsl,
                configs,
                scheduler,
                org.tasksyncronizer.core.initialload.Connectors.of(Map.of(OWN, own, EXTERNAL, external)),
                Duration.ofMinutes(3),
                Duration.ofMinutes(1));
        return new FlowLifecycleService(
                dsl,
                configs,
                new org.tasksyncronizer.core.flowconfig.FlowConfigService(
                        dsl,
                        configs,
                        new FlowConfigValidator(
                                SectionSchemaRegistry.of(List.of(PairLifecycleSections.DEFERRED_WORK)),
                                DeployedConnectors.unknown())),
                new FlowStateRepository(),
                new FlowConfigRevisionRepository(Clock.system(ZoneOffset.UTC)),
                new EntityPairRepository(),
                activation,
                scheduler);
    }

    private static String validDocument() {
        return """
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "selections": {"task": {}}}""";
    }

    private static String otherDocument() {
        return """
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "selections": {"defect": {}}}""";
    }

    private static InMemoryConnector aConnector() {
        return InMemoryConnector.builder()
                .capabilities(ConnectorCapabilities.builder().build())
                .build();
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
