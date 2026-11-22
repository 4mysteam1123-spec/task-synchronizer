package org.tasksyncronizer.core.activation;

import org.tasksyncronizer.core.mapping.EnumDictionaryFields;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.attachments.AttachmentSections;
import org.tasksyncronizer.core.deletions.DeletionsSections;
import org.tasksyncronizer.core.flowconfig.OneWayFlows;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigSaveResult;
import org.tasksyncronizer.core.flowconfig.FlowConfigService;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.InitialLoadBatchHandler;
import org.tasksyncronizer.core.initialload.LoadProgress;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.mapping.MappingSections;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.PairLifecycleSections;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Активация: поток, у которого есть сохранённый документ, начинает делать
 * работу, и перестаёт (F1, F12, D33, D34, D120).
 *
 * <p>С появлением поверхности управления (`flow-admin-api`) активация больше не
 * принимает документ и не создаёт строку потока: и то и другое — работа
 * поверхности (FAPI-2, FAPI-3), а активация, принимающая документ, позволяла бы
 * активировать поток одним документом, храня другой.
 */
class FlowActivationTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Duration BACKFILL_CADENCE = Duration.ofMinutes(3);

    private static final Duration POLL_CADENCE = Duration.ofMinutes(2);

    private static final String OWN = "sferaTasks";
    private static final String EXTERNAL = "someTracker";

    private DSLContext dsl;
    private FlowJobScheduler scheduler;
    private FlowActivation activation;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        scheduler = FlowJobScheduler.create(dataSource(), new EnumMap<>(FlowJobKind.class));
        activation = activationOver(aConnector(), aConnector());
    }

    @AfterEach
    void clearSchedules() {
        scheduler.close();
        dsl.execute("delete from scheduled_tasks");
    }

    @Test
    @DisplayName("FA-1.5: поток с сохранённой конфигурацией ставится в расписание, а документ не трогается")
    void aFlowWithAStoredConfigurationIsScheduledAndItsDocumentIsLeftAlone() {
        UUID flowId = configuredFlow(validDocument());

        FlowActivationResult result = activation.activate(flowId);

        assertThat(result)
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.type(
                        FlowActivationResult.Activated.class))
                .satisfies(activated -> assertThat(activated.configVersion()).isEqualTo(1L));
        assertThat(new FlowConfigRepository().find(dsl, flowId))
                .as("активация не сохраняет документ: ей его не передают")
                .hasValueSatisfying(stored -> assertThat(stored.version()).isEqualTo(1L));
        assertThat(scheduler.nextExecution(flowId, FlowJobKind.INITIAL_LOAD)).isPresent();
        assertThat(scheduler.nextExecution(flowId, FlowJobKind.DEFERRED_TTL_EXPIRY)).isPresent();
    }

    @Test
    @DisplayName("FA-1.4: поток без сохранённой конфигурации не активируется")
    void aFlowWithNoStoredConfigurationIsRefusedAndSchedulesNothing() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);

        FlowActivationResult result = activation.activate(flowId);

        assertThat(result).isInstanceOf(FlowActivationResult.NotConfigured.class);
        assertThat(nothingIsScheduledFor(flowId))
                .as("поток, который выглядит активированным и молча ничего не делает, — худший исход")
                .isTrue();
    }

    @Test
    @DisplayName("FA-1.1: активация не создаёт строку потока")
    void aFlowThatDoesNotExistIsNotCreatedByActivation() {
        UUID flowId = UUID.randomUUID();

        FlowActivationResult result = activation.activate(flowId);

        assertThat(result).isInstanceOf(FlowActivationResult.UnknownFlow.class);
        assertThat(new FlowRepository(dsl).findLockKey(flowId))
                .as("создание строки потока принадлежит поверхности управления (FAPI-2)")
                .isEmpty();
        assertThat(nothingIsScheduledFor(flowId)).isTrue();
    }

    @Test
    @DisplayName("FA-2: сторона называет коннектор, который развёртывание не обслуживает")
    void aSideNamingAConnectorThisDeploymentDoesNotServeFailsNamingBoth() {
        UUID flowId = configuredFlow("""
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "notDeployed"}},
                 "selections": {"task": {}}}""");

        FlowActivationResult result = activation.activate(flowId);

        assertThat(result)
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.type(
                        FlowActivationResult.UnservedConnector.class))
                .satisfies(unserved -> {
                    assertThat(unserved.side()).isEqualTo(SideLabel.B);
                    assertThat(unserved.connector()).isEqualTo("notDeployed");
                });
        assertThat(nothingIsScheduledFor(flowId))
                .as("каждый пакет падал бы под локом потока такт за тактом и выглядел бы повторяющейся"
                        + " ошибкой задания, а не ошибкой развёртывания, которой является")
                .isTrue();
    }

    @Test
    @DisplayName("FA-3.1: поток, не объявивший ни одной секции планирования, получает три задания")
    void exactlyTheJobKindsWithAWorkingHandlerAreScheduled() {
        UUID flowId = configuredFlow(validDocument());

        activation.activate(flowId);

        assertThat(FlowActivation.scheduledKindsFor(documentOf(flowId)))
                .containsExactlyInAnyOrder(FlowJobKind.INITIAL_LOAD, FlowJobKind.DEFERRED_TTL_EXPIRY,
                        FlowJobKind.POLL_MERGE_TICK);
        assertThat(scheduler.nextExecution(flowId, FlowJobKind.REVISION_REPLAY)).isEmpty();
        assertThat(scheduler.nextExecution(flowId, FlowJobKind.CROSS_FLOW_RECOMPUTE)).isEmpty();
        assertThat(scheduler.nextExecution(flowId, FlowJobKind.RECONCILIATION_PASS))
                .as("сверочный проход принадлежит способности, объявляемой документом: поток, не"
                        + " объявивший её, не платит за неё ни локом, ни чтениями внешних систем")
                .isEmpty();
    }

    @Test
    @DisplayName("FA-3.2: сверочный проход планируется только потоку, объявившему перенос удалений")
    void aDeclaredCapabilitysJobKindIsScheduledOnlyForTheFlowThatDeclaredIt() {
        UUID declaring = configuredFlow("""
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "selections": {"task": {}},
                 "deletions": {"transferDeletions": true}}""");
        UUID silent = configuredFlow(validDocument());

        activation.activate(declaring);
        activation.activate(silent);

        assertThat(scheduler.nextExecution(declaring, FlowJobKind.RECONCILIATION_PASS)).isPresent();
        assertThat(scheduler.nextExecution(silent, FlowJobKind.RECONCILIATION_PASS))
                .as("набор запланированного различается между потоками одного развёртывания и"
                        + " вычисляется для потока, а не берётся константой")
                .isEmpty();
        assertThat(FlowActivation.scheduledKindsFor(documentOf(declaring)))
                .contains(FlowJobKind.RECONCILIATION_PASS);
    }

    @Test
    @DisplayName("LINK-9.4: задание вложений планируется только потоку, объявившему перенос")
    void theAttachmentJobIsScheduledOnlyForTheFlowThatDeclaredTheTransfer() {
        UUID declaring = configuredFlow(OneWayFlows.carryingOneWay(document("""
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "attachments": {"transferAttachments": true},
                 "selections": {"task": {"mappings": {"A": {
                   "canonFields": {"attachments": {"kind": "attachmentRef"}},
                   "read": {"attachments": [{"nativeField": "attachments",
                                             "expression": "attachments.{'id': storageId}"}]}}}}}}""")).toString());
        UUID silent = configuredFlow(validDocument());

        activation.activate(declaring);
        activation.activate(silent);

        assertThat(scheduler.nextExecution(declaring, FlowJobKind.ATTACHMENT_TRANSFER)).isPresent();
        assertThat(scheduler.nextExecution(silent, FlowJobKind.ATTACHMENT_TRANSFER))
                .as("поток, ничего не объявивший, не платит за перенос вложений ни локом, ни чтениями"
                        + " — это второй вид задания, зависящий от документа, после сверочного прохода")
                .isEmpty();
    }

    @Test
    @DisplayName("CMT-4.1: задание комментариев планируется только потоку, объявившему перенос")
    void theCommentJobIsScheduledOnlyForTheFlowThatDeclaredTheTransfer() {
        UUID declaring = configuredFlow("""
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "comments": {"transferComments": true, "attribution": "header"},
                 "selections": {"task": {}}}""");
        UUID silent = configuredFlow(validDocument());

        activation.activate(declaring);
        activation.activate(silent);

        assertThat(scheduler.nextExecution(declaring, FlowJobKind.COMMENT_TRANSFER)).isPresent();
        assertThat(scheduler.nextExecution(silent, FlowJobKind.COMMENT_TRANSFER))
                .as("поток, ничего не объявивший, не платит за перенос комментариев ни локом, ни"
                        + " чтениями — третий вид задания, зависящий от документа, после сверочного"
                        + " прохода и вложений")
                .isEmpty();
        assertThat(FlowActivation.scheduledKindsFor(documentOf(declaring)))
                .contains(FlowJobKind.COMMENT_TRANSFER);
    }

    @Test
    @DisplayName("FA-3.2: объявленное явным false — то же, что не объявленное вовсе")
    void anExplicitlyDisabledCapabilityIsScheduledLikeOneThatWasNeverDeclared() {
        UUID flowId = configuredFlow("""
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "selections": {"task": {}},
                 "deletions": {"transferDeletions": false}}""");

        activation.activate(flowId);

        assertThat(scheduler.nextExecution(flowId, FlowJobKind.RECONCILIATION_PASS)).isEmpty();
    }

    @Test
    @DisplayName("CD-6.3: активированный поток получает в расписании POLL_MERGE_TICK")
    void anActivatedFlowIsScheduledToPoll() {
        UUID flowId = configuredFlow(validDocument());

        activation.activate(flowId);

        assertThat(scheduler.nextExecution(flowId, FlowJobKind.POLL_MERGE_TICK))
                .as("тело цикла, поставленное без внесения вида задания в набор планируемых, не"
                        + " вызывается ни разу и неотличимо от скелета, который оно заменило")
                .isPresent();
    }

    @Test
    @DisplayName("CD-13.1: такт опроса идёт с интервалом развёртывания, а не документа")
    void thePollCadenceComesFromTheDeploymentSettingRatherThanFromTheDocument() {
        UUID flowId = configuredFlow(validDocument());

        activation.activate(flowId);

        assertThat(taskDataOf(flowId, FlowJobKind.POLL_MERGE_TICK))
                .as("как часто задание берёт advisory lock потока — вопрос пропускной способности"
                        + " обслуживающих узлов, а не аналитика (D60)")
                .contains("PT2M");
    }

    @Test
    @DisplayName("FA-4: интервал обхода объявляет секция документа")
    void theSweepRunsAtTheIntervalTheFlowsOwnConfigurationDeclares() {
        UUID flowId = configuredFlow("""
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "selections": {"task": {}},
                 "deferredWork": {"ttl": "PT36H", "sweepInterval": "PT5M"}}""");

        activation.activate(flowId);

        assertThat(taskDataOf(flowId, FlowJobKind.DEFERRED_TTL_EXPIRY))
                .as("секция уже объявляет его; интервал, выдуманный в месте активации, был бы вторым"
                        + " ответом на вопрос, на который конфигурация уже ответила")
                .contains("PT5M");
    }

    @Test
    @DisplayName("FA-4: поток без секции обходится по её собственному умолчанию")
    void aFlowDeclaringNoDeferredWorkSectionSweepsAtThatSectionsOwnDefault() {
        UUID flowId = configuredFlow(validDocument());

        FlowActivationResult result = activation.activate(flowId);

        assertThat(result).isInstanceOf(FlowActivationResult.Activated.class);
        assertThat(taskDataOf(flowId, FlowJobKind.DEFERRED_TTL_EXPIRY)).contains("PT15M");
    }

    @Test
    @DisplayName("FA-4: периодичность загрузки — настройка развёртывания, а не документа")
    void theBackfillCadenceComesFromTheDeploymentSettingRatherThanFromTheDocument() {
        UUID flowId = configuredFlow(validDocument());

        activation.activate(flowId);

        assertThat(taskDataOf(flowId, FlowJobKind.INITIAL_LOAD))
                .as("как часто загрузка берёт лок потока — вопрос пропускной способности развёртывания,"
                        + " а не аналитика")
                .contains("PT3M");
    }

    @Test
    @DisplayName("FA-5.1: остановить → заменить документ → активировать")
    void aStoppedFlowWhoseDocumentWasReplacedIsActivatedWithTheNewInterval() {
        UUID flowId = configuredFlow(validDocument());
        activation.activate(flowId);

        activation.deactivate(flowId);
        save(flowId, """
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "selections": {"task": {}},
                 "deferredWork": {"ttl": "PT36H", "sweepInterval": "PT9M"}}""");
        FlowActivationResult again = activation.activate(flowId);

        assertThat(again).isInstanceOf(FlowActivationResult.Activated.class);
        assertThat(scheduledRowsFor(flowId))
                .as("постановка в расписание — вставка-или-перепланирование, поэтому на пару"
                        + " (поток, вид) остаётся одна строка, сколько бы раз ни выполнялась активация")
                .isEqualTo(FlowActivation.scheduledKindsFor(documentOf(flowId)).size());
        assertThat(taskDataOf(flowId, FlowJobKind.DEFERRED_TTL_EXPIRY)).contains("PT9M");
        assertThat(new FlowConfigRepository().find(dsl, flowId))
                .hasValueSatisfying(stored -> assertThat(stored.version()).isEqualTo(2L));
    }

    @Test
    @DisplayName("FA-5.3: повторная активация не трогает конфигурацию и её версию")
    void reActivatingAnActiveFlowLeavesItsConfigurationAndVersionAlone() {
        UUID flowId = configuredFlow(validDocument());
        activation.activate(flowId);
        JsonNode before = new FlowConfigRepository().find(dsl, flowId).orElseThrow().document();

        FlowActivationResult again = activation.activate(flowId);

        assertThat(again)
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.type(
                        FlowActivationResult.Activated.class))
                .satisfies(activated -> assertThat(activated.configVersion()).isEqualTo(1L));
        assertThat(new FlowConfigRepository().find(dsl, flowId))
                .hasValueSatisfying(stored -> {
                    assertThat(stored.version())
                            .as("документа активации не передают, и заменяется конфигурация только"
                                    + " через путь сохранения (FAPI-3)")
                            .isEqualTo(1L);
                    assertThat(stored.document()).isEqualTo(before);
                });
        assertThat(scheduledRowsFor(flowId)).isEqualTo(FlowActivation.scheduledKindsFor(documentOf(flowId)).size());
    }

    @Test
    @DisplayName("FA-5.2: повторная активация не перезапускает идущую загрузку")
    void reActivatingAFlowWhoseLoadHasPartlyDrainedLeavesItsProgressAlone() {
        UUID flowId = configuredFlow(validDocument());
        activation.activate(flowId);
        LoadProgressRepository progress = new LoadProgressRepository();
        progress.commit(dsl, flowId, "task", SideLabel.B, InitialLoadBatchHandler.DEFAULT_SCOPE,
                ScopeDescriptor.everything(), Optional.of(new PageCursor("half-way")));

        activation.activate(flowId);

        assertThat(progress.find(dsl, flowId, "task", SideLabel.B, InitialLoadBatchHandler.DEFAULT_SCOPE)
                .flatMap(LoadProgress::cursor))
                .as("повторная активация — путь починки частичного отказа; перезапуск загрузки с"
                        + " первой страницы перечитал бы всё уже спаренное")
                .contains(new PageCursor("half-way"));
    }

    @Test
    @DisplayName("FA-6: деактивация снимает все задания и ничего не забывает")
    void deactivationRemovesEveryJobAndLeavesTheFlowsStateIntact() {
        UUID flowId = configuredFlow(validDocument());
        activation.activate(flowId);
        LoadProgressRepository progress = new LoadProgressRepository();
        progress.commit(dsl, flowId, "task", SideLabel.B, InitialLoadBatchHandler.DEFAULT_SCOPE,
                ScopeDescriptor.everything(), Optional.of(new PageCursor("half-way")));

        activation.deactivate(flowId);

        assertThat(nothingIsScheduledFor(flowId)).isTrue();
        assertThat(new FlowConfigRepository().find(dsl, flowId))
                .as("деактивация останавливает поток; она его не забывает")
                .isPresent();
        assertThat(progress.find(dsl, flowId, "task", SideLabel.B, InitialLoadBatchHandler.DEFAULT_SCOPE)
                .flatMap(LoadProgress::cursor))
                .contains(new PageCursor("half-way"));
    }

    @Test
    @DisplayName("FA-6: остановленный и снова активированный поток возобновляет с зафиксированного курсора")
    void aDeactivatedFlowActivatedAgainResumesFromTheCursorItsLastBatchCommitted() {
        UUID flowId = configuredFlow(validDocument());
        activation.activate(flowId);
        new LoadProgressRepository().commit(dsl, flowId, "task", SideLabel.B,
                InitialLoadBatchHandler.DEFAULT_SCOPE, ScopeDescriptor.everything(),
                Optional.of(new PageCursor("half-way")));
        activation.deactivate(flowId);

        activation.activate(flowId);

        assertThat(scheduler.nextExecution(flowId, FlowJobKind.INITIAL_LOAD)).isPresent();
        assertThat(new LoadProgressRepository()
                .find(dsl, flowId, "task", SideLabel.B, InitialLoadBatchHandler.DEFAULT_SCOPE)
                .flatMap(LoadProgress::cursor))
                .contains(new PageCursor("half-way"));
    }

    @Test
    @DisplayName("FA-6: деактивация потока, который никогда не активировался, — тишина")
    void deactivatingAFlowThatWasNeverActivatedIsQuiet() {
        activation.deactivate(UUID.randomUUID());
    }

    @Test
    @DisplayName("FA-9.2 / FA-9.5: сторона, не давшая доступа, отказывает активации и ничего"
            + " не ставит в расписание")
    void aSideThatDoesNotGrantAccessRefusesTheActivationAndSchedulesNothing() {
        UUID flowId = configuredFlow(validDocument());
        FlowActivation refusing = activationOver(
                aConnector(), aConnector().refuseAccess(new ConnectorException("collection unreachable")));

        FlowActivationResult result = refusing.activate(flowId);

        assertThat(result)
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.type(
                        FlowActivationResult.SystemUnavailable.class))
                .satisfies(refusal -> {
                    assertThat(refusal.side()).isEqualTo(SideLabel.B);
                    assertThat(refusal.connector()).isEqualTo(EXTERNAL);
                    assertThat(refusal.reason())
                            .as("наружу идёт тип отказа, а не его текст: исход уходит в тело"
                                    + " HTTP-ответа (FAPI-6.3), а текст коннектор строит из того,"
                                    + " что бросила клиентская библиотека")
                            .isEqualTo(ConnectorException.class.getSimpleName())
                            .doesNotContain("collection unreachable");
                });
        assertThat(nothingIsScheduledFor(flowId)).isTrue();
        assertThat(new FlowConfigRepository().find(dsl, flowId))
                .as("на пути активации нет ни одной записи, поэтому её отказ оставляет поток"
                        + " ровно таким, каким он был")
                .hasValueSatisfying(stored -> assertThat(stored.version()).isEqualTo(1L));
    }

    @Test
    @DisplayName("FA-9: каждая сторона спрашивается о доступе ровно один раз")
    void eachSideIsAskedForAccessExactlyOnce() {
        InMemoryConnector own = aConnector();
        InMemoryConnector external = aConnector();
        UUID flowId = configuredFlow(twoSelections());

        activationOver(own, external).activate(flowId);

        assertThat(own.accessChecks())
                .as("checkAccess не принимает выборки, поэтому поток, объявляющий две, всё равно"
                        + " спрашивает по одному разу на сторону")
                .isEqualTo(1);
        assertThat(external.accessChecks()).isEqualTo(1);
    }

    @Test
    @DisplayName("FA-9.4: отказ, до которого коннектор не дошёл, не выдаётся за отказ внешней системы")
    void aFailureTheConnectorNeverCalledAnExternalRefusalIsNotReportedAsOne() {
        UUID flowId = configuredFlow(validDocument());
        FlowActivation broken = activationOver(aConnector(), aConnector().refuseAccess(
                new IllegalStateException("connector bean is missing its collection url")));

        assertThatThrownBy(() -> broken.activate(flowId))
                .as("SystemUnavailable означает «повторите через минуту», а это единственный совет,"
                        + " на который дефект никогда не отвечает: его повторяли бы вечно, и сбой"
                        + " никогда не проявился бы как сбой")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("collection url");
    }

    @Test
    @DisplayName("FA-9.6: документ, называющий нативное поле, которого нет ни у одной системы, активируется")
    void aDocumentNamingANativeFieldNeitherSystemHasIsActivated() {
        UUID flowId = configuredFlow(mapsFieldsNeitherSystemHas(), mappingSections());

        FlowActivationResult result = mappingActivation(aConnector(), aConnector()).activate(flowId);

        assertThat(result)
                .as("сравнивать нативное имя не с чем, и активация не притворяется, что сравнила"
                        + " (FA-9.6): имя проверяет первая запись, которая им воспользуется")
                .isInstanceOf(FlowActivationResult.Activated.class);
        assertThat(scheduler.nextExecution(flowId, FlowJobKind.INITIAL_LOAD)).isPresent();
        assertThat(new FlowConfigRepository().find(dsl, flowId))
                .as("и он хранится как написан — выдуманные имена доходят до внешней системы ровно"
                        + " так, как их набрал автор документа")
                .get()
                .satisfies(stored -> assertThat(stored.document().toString())
                        .contains("no_such_field_on_either_side"));
    }

    @Test
    @DisplayName("FA-9.6: у такого документа всё равно спрашивают доступ на каждой стороне")
    void everySideOfSuchADocumentIsStillAskedForAccess() {
        // Вторая половина FA-9.6, и та, что не даёт прочитать его как «активация
        // не спрашивает внешние системы ни о чём». Она спрашивает одно, и только
        // одно: принят ли учётный признак (CONN-22).
        InMemoryConnector own = aConnector();
        InMemoryConnector external = aConnector();
        UUID flowId = configuredFlow(mapsFieldsNeitherSystemHas(), mappingSections());

        mappingActivation(own, external).activate(flowId);

        assertThat(own.accessChecks()).isEqualTo(1);
        assertThat(external.accessChecks()).isEqualTo(1);
    }

    // ----------------------------------------------------------------- utils

    private static String twoSelections() {
        return """
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "selections": {"task": {}, "defect": {}}}""";
    }

    /**
     * Четыре канонических поля, отображённых на нативные имена, выдуманные
     * здесь, читаемые и записываемые на обеих сторонах.
     *
     * <p>Предмет FA-9.6: пока обнаружение схемы существовало, сохранение такого
     * документа отказывало — каждый {@code nativeField} сверялся со схемой,
     * прочитанной из внешней системы. Теперь их не сверяет ничто, ни в какой
     * более поздний момент тоже, поэтому документ активируется, а имена едут
     * как написаны. Документ, не отображающий <em>ничего</em>, прошёл бы этот
     * тест независимо от того, сверяет активация нативные имена или нет.
     */
    private static String mapsFieldsNeitherSystemHas() {
        return """
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"},
                                          "owner": {"kind": "scalar"}},
                          "read": {
                            "title": [{"nativeField": "no_such_field_on_either_side",
                                       "expression": "no_such_field_on_either_side"}],
                            "owner": [{"nativeField": "KL.InventedOwner", "expression": "KL.InventedOwner"}]},
                          "write": {
                            "title": [{"nativeField": "no_such_field_on_either_side", "expression": "$"}],
                            "owner": [{"nativeField": "KL.InventedOwner", "expression": "$"}]}},
                    "B": {"canonFields": {"title": {"kind": "scalar"},
                                          "owner": {"kind": "scalar"}},
                          "read": {
                            "title": [{"nativeField": "Made.Up.Title", "expression": "\\"Made.Up.Title\\""}],
                            "owner": [{"nativeField": "Made.Up.Owner", "expression": "\\"Made.Up.Owner\\""}]},
                          "write": {
                            "title": [{"nativeField": "Made.Up.Title", "expression": "$"}],
                            "owner": [{"nativeField": "Made.Up.Owner", "expression": "$"}]}}}}}}""";
    }

    private static String validDocument() {
        return """
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "selections": {"task": {}}}""";
    }

    /** Строка потока плюс сохранённый документ — то, что оставляет за собой поверхность. */
    private UUID configuredFlow(String json) {
        return configuredFlow(json, deferredWorkOnly());
    }

    private UUID configuredFlow(String json, SectionSchemaRegistry sections) {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);
        FlowConfigSaveResult saved = configService(sections).save(dsl, flowId, document(json), 0L);
        assertThat(saved).isInstanceOf(FlowConfigSaveResult.Saved.class);
        return flowId;
    }

    private void save(UUID flowId, String json) {
        long version = new FlowConfigRepository().versionOf(dsl, flowId).orElseThrow();
        assertThat(configService(deferredWorkOnly()).save(dsl, flowId, document(json), version))
                .isInstanceOf(FlowConfigSaveResult.Saved.class);
    }

    private FlowConfigService configService(SectionSchemaRegistry sections) {
        return new FlowConfigService(dsl, new FlowConfigRepository(),
                new FlowConfigValidator(sections, DeployedConnectors.unknown()));
    }

    /**
     * Every section a document in this class declares — the two that decide
     * which job kinds get scheduled among them, since that is what this class
     * is about.
     */
    private static SectionSchemaRegistry deferredWorkOnly() {
        return SectionSchemaRegistry.of(List.of(
                PairLifecycleSections.DEFERRED_WORK,
                DeletionsSections.DELETIONS,
                AttachmentSections.ATTACHMENTS,
                org.tasksyncronizer.core.comments.CommentSections.COMMENTS,
                MappingSections.mappings(EnumDictionaryFields.none()),
                MappingSections.SKIP_RULES));
    }

    /** Документ, который поток в самом деле хранит, — то, что читает активация. */
    private JsonNode documentOf(UUID flowId) {
        return new FlowConfigRepository().find(dsl, flowId).orElseThrow().document();
    }

    private static SectionSchemaRegistry mappingSections() {
        return SectionSchemaRegistry.of(List.of(
                PairLifecycleSections.DEFERRED_WORK,
                MappingSections.mappings(EnumDictionaryFields.none()),
                MappingSections.SKIP_RULES));
    }

    private boolean nothingIsScheduledFor(UUID flowId) {
        for (FlowJobKind kind : FlowJobKind.values()) {
            if (scheduler.nextExecution(flowId, kind).isPresent()) {
                return false;
            }
        }
        return true;
    }

    private int scheduledRowsFor(UUID flowId) {
        return dsl.fetchSingle("select count(*) from scheduled_tasks where task_instance like ?",
                        flowId + ":%")
                .get(0, Integer.class);
    }

    private String taskDataOf(UUID flowId, FlowJobKind kind) {
        return dsl.fetchSingle(
                        "select convert_from(task_data, 'UTF8') as data from scheduled_tasks"
                                + " where task_instance = ?", flowId + ":" + kind.name())
                .get("data", String.class);
    }

    @Test
    @DisplayName("остановка отпускает то, что процесс держал за поток")
    void deactivatingAFlowTellsWhoeverHoldsProcessLocalStateAboutIt() {
        UUID flowId = configuredFlow(validDocument());
        List<UUID> forgotten = new ArrayList<>();
        FlowActivation activation = new FlowActivation(
                dsl,
                new FlowConfigRepository(),
                scheduler,
                Connectors.of(Map.of(OWN, aConnector(), EXTERNAL, aConnector())),
                BACKFILL_CADENCE,
                POLL_CADENCE,
                forgotten::add);
        activation.activate(flowId);

        activation.deactivate(flowId);

        assertThat(forgotten)
                .as("метрики потока — гейдж, который пересчитывается на каждом скрейпе: не снятый,"
                        + " он вечно публикует растущее устаревание намеренно остановленного потока,"
                        + " и алерт на этом горит до перезапуска процесса")
                .containsExactly(flowId);
        assertThat(nothingIsScheduledFor(flowId)).isTrue();
    }

    private static InMemoryConnector aConnector() {
        return InMemoryConnector.builder()
                .capabilities(ConnectorCapabilities.builder().build())
                .build();
    }

    private FlowActivation mappingActivation(Connector own, Connector external) {
        return activationOver(own, external);
    }

    private FlowActivation activationOver(Connector own, Connector external) {
        return new FlowActivation(
                dsl,
                new FlowConfigRepository(),
                scheduler,
                Connectors.of(Map.of(OWN, own, EXTERNAL, external)),
                BACKFILL_CADENCE,
                POLL_CADENCE);
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
