package org.tasksyncronizer.core.flowadmin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.ExecuteContext;
import org.jooq.ExecuteListener;
import org.jooq.ExecuteType;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.activation.FlowActivation;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigService;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.type;

/**
 * Р4 / D127: подача документа и запуск того же потока, идущие одновременно.
 *
 * <p>Шлюз «переконфигурировать можно только остановленный поток» проверяется в
 * начале транзакции сохранения, а между этой проверкой и фиксацией документа
 * лежит вся валидация. Если шлюз — только наблюдение, в это окно помещается
 * целый запуск, и новый документ достаётся <em>работающему</em> потоку: ровно
 * тот класс гонки, ради устранения которого существует D127.
 *
 * <p>Гонка здесь построена, а не выиграна ожиданием: запуск выполняется целиком
 * внутри чужой транзакции, ровно перед её записью документа.
 */
class ConfigurationSaveAgainstStartTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private DSLContext dsl;
    private FlowJobScheduler scheduler;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        scheduler = FlowJobScheduler.create(dataSource(), new EnumMap<>(FlowJobKind.class));
    }

    @AfterEach
    void close() {
        scheduler.close();
        dsl.execute("delete from scheduled_tasks");
    }

    @Test
    @DisplayName("FAPI-7.2 / Р4: документ, поданный потоку, запущенному во время его валидации,"
            + " не сохраняется")
    void aSaveWhoseFlowWasStartedWhileItValidatedIsRefusedAndStoresNothing() {
        FlowLifecycleService flows = lifecycleOver(dsl);
        UUID flowId = ((FlowAdminOutcome.Created) flows.create()).flowId();
        assertThat(flows.saveConfiguration(flowId, document(firstDocument())))
                .isInstanceOf(FlowAdminOutcome.ConfigurationSaved.class);

        AtomicBoolean raced = new AtomicBoolean();
        // Сохранение уже прочитало STOPPED и вот-вот запишет документ. Запуск
        // проходит здесь целиком: до этого места выполнялись только чтения,
        // поэтому строка потока ещё никем не заперта.
        DSLContext racing = DSL.using(dsl.configuration().derive(new ExecuteListener() {
            @Override
            public void executeStart(ExecuteContext ctx) {
                if (ctx.type() == ExecuteType.WRITE && raced.compareAndSet(false, true)) {
                    assertThat(lifecycleOver(dsl).start(flowId))
                            .isInstanceOf(FlowAdminOutcome.Started.class);
                }
            }
        }));

        FlowAdminOutcome refused = lifecycleOver(racing).saveConfiguration(flowId, document(replacement()));

        assertThat(raced).as("гонка построена: запуск состоялся внутри чужой транзакции").isTrue();
        assertThat(refused)
                .asInstanceOf(type(FlowAdminOutcome.FlowIsActive.class))
                .satisfies(refusal -> assertThat(refusal.reason()).isEqualTo("FLOW_IS_ACTIVE"));
        assertThat(lifecycleOver(dsl).configurationOf(flowId))
                .as("иначе следующий такт работающего потока перечитал бы новый документ посреди"
                        + " backfill — то, что D127 запрещает, разрешая правку только как"
                        + " остановить → заменить → запустить")
                .hasValueSatisfying(stored -> {
                    assertThat(stored.document()).isEqualTo(document(firstDocument()));
                    assertThat(stored.version()).isEqualTo(1L);
                });
        assertThat(lifecycleOver(dsl).revisionsOf(flowId))
                .as("откат забирает с собой и запись в историю: версии без документа не остаётся")
                .hasSize(1);
    }

    @Test
    @DisplayName("FAPI-4.5: отказ активации из-за снятой конфигурации оставляет поток STOPPED")
    void anActivationRefusedForWantOfAConfigurationLeavesTheFlowStopped() {
        FlowLifecycleService flows = lifecycleOver(dsl);
        UUID flowId = ((FlowAdminOutcome.Created) flows.create()).flowId();
        assertThat(flows.saveConfiguration(flowId, document(firstDocument())))
                .isInstanceOf(FlowAdminOutcome.ConfigurationSaved.class);

        AtomicBoolean stateWritten = new AtomicBoolean();
        AtomicBoolean configRemoved = new AtomicBoolean();
        // Документ снимают в обход поверхности между транзакцией запуска,
        // которая уже записала ACTIVE, и активацией, которая только сейчас
        // пойдёт его читать: первое чтение после записи состояния и есть
        // чтение документа активацией, а транзакция к этому моменту
        // зафиксирована — блокировка строки снята.
        DSLContext racing = DSL.using(dsl.configuration().derive(new ExecuteListener() {
            @Override
            public void executeStart(ExecuteContext ctx) {
                if (ctx.type() == ExecuteType.WRITE) {
                    stateWritten.set(true);
                } else if (ctx.type() == ExecuteType.READ
                        && stateWritten.get() && configRemoved.compareAndSet(false, true)) {
                    dsl.execute("update flow set config = null where id = ?", flowId);
                }
            }
        }));

        FlowAdminOutcome refused = lifecycleOver(racing).start(flowId);

        assertThat(configRemoved).as("гонка построена: документ снят до чтения активацией").isTrue();
        assertThat(refused)
                .asInstanceOf(type(FlowAdminOutcome.NotConfigured.class))
                .satisfies(refusal -> assertThat(refusal.reason()).isEqualTo("FLOW_NOT_CONFIGURED"));
        assertThat(lifecycleOver(dsl).find(flowId).orElseThrow().desiredState())
                .as("отказ, про который FAPI-4.5 говорит «оставляет STOPPED», обязан его оставить:"
                        + " иначе в колонке ACTIVE, в расписании пусто, и от потока,"
                        + " активированного не полностью, это не отличить")
                .isEqualTo(FlowState.STOPPED);
        assertThat(lifecycleOver(dsl).find(flowId).orElseThrow().schedule()).isEmpty();
    }

    private FlowLifecycleService lifecycleOver(DSLContext context) {
        FlowConfigRepository configs = new FlowConfigRepository();
        FlowConfigValidator validator =
                new FlowConfigValidator(SectionSchemaRegistry.empty(), DeployedConnectors.unknown());
        return new FlowLifecycleService(
                context,
                configs,
                new FlowConfigService(context, configs, validator),
                new FlowStateRepository(),
                new FlowConfigRevisionRepository(Clock.system(ZoneOffset.UTC)),
                new EntityPairRepository(),
                new FlowActivation(
                        context,
                        configs,
                        scheduler,
                        Connectors.of(Map.of(
                                "sferaTasks", InMemoryConnector.builder().build(),
                                "someTracker", InMemoryConnector.builder().build())),
                        Duration.ofMinutes(3),
                        Duration.ofMinutes(1)),
                scheduler);
    }

    private static String firstDocument() {
        return """
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "selections": {"task": {}}}""";
    }

    private static String replacement() {
        return """
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "selections": {"defect": {}}}""";
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
