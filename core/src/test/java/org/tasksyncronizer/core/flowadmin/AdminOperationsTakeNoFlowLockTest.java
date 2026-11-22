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
import org.tasksyncronizer.core.orchestration.FlowLock;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Правило AGENTS.md: всё, что меняет строки {@code entity_pair} потока,
 * выполняется под его advisory lock (D34). Операции поверхности управления —
 * намеренное исключение, ровно как путь сохранения конфигурации и активация:
 * ни одна из них не меняет ни одной пары.
 *
 * <p>Проверяется, а не только документируется, потому что «взять лок и здесь
 * тоже» выглядит очевидным приведением к единообразию для всякого, кто встретит
 * эту службу без объяснения, — а ущерб виден только здесь: сохранение,
 * ожидающее конца идущего пакета (минуты, для первичной загрузки), и, что хуже,
 * <b>остановка, которую нельзя выполнить, пока поток занят</b>, — то есть
 * именно тогда, когда она оператору нужнее всего.
 */
class AdminOperationsTakeNoFlowLockTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "someTracker"}},
             "selections": {"task": {}}}""";

    private DSLContext dsl;
    private FlowJobScheduler scheduler;
    private FlowLifecycleService flows;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        scheduler = FlowJobScheduler.create(dataSource(), new EnumMap<>(FlowJobKind.class));
        FlowConfigRepository configs = new FlowConfigRepository();
        FlowConfigValidator validator =
                new FlowConfigValidator(SectionSchemaRegistry.empty(), DeployedConnectors.unknown());
        flows = new FlowLifecycleService(
                dsl,
                configs,
                new FlowConfigService(dsl, configs, validator),
                new FlowStateRepository(),
                new FlowConfigRevisionRepository(Clock.system(ZoneOffset.UTC)),
                new EntityPairRepository(),
                new FlowActivation(
                        dsl,
                        configs,
                        scheduler,
                        Connectors.of(Map.of(
                                "sferaTasks", InMemoryConnector.builder().build(),
                                "someTracker", InMemoryConnector.builder().build())),
                        Duration.ofMinutes(1),
                        Duration.ofMinutes(1)),
                scheduler);
    }

    @AfterEach
    void clearSchedules() {
        scheduler.close();
        dsl.execute("delete from scheduled_tasks");
    }

    @Test
    @DisplayName("FAPI-3 / FAPI-4: поток настраивается, запускается и останавливается, пока его пакет держит advisory lock")
    void everyLifecycleOperationCompletesWhileARunningBatchHoldsTheFlowsLock() throws Exception {
        UUID flowId = ((FlowAdminOutcome.Created) flows.create()).flowId();

        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        AtomicReference<Boolean> ranUnderLock = new AtomicReference<>();

        Thread batch = new Thread(() -> ranUnderLock.set(new FlowLock(dataSource())
                .tryRunExclusively(flowId, locked -> {
                    lockHeld.countDown();
                    try {
                        releaseLock.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                })));
        batch.start();

        try {
            assertThat(lockHeld.await(30, TimeUnit.SECONDS)).isTrue();

            AtomicReference<FlowAdminOutcome> validated = new AtomicReference<>();
            AtomicReference<FlowAdminOutcome> saved = new AtomicReference<>();
            AtomicReference<FlowAdminOutcome> started = new AtomicReference<>();
            AtomicReference<FlowAdminOutcome> stopped = new AtomicReference<>();
            Thread operator = new Thread(() -> {
                validated.set(flows.validateConfiguration(flowId, document()));
                saved.set(flows.saveConfiguration(flowId, document()));
                started.set(flows.start(flowId));
                stopped.set(flows.stop(flowId));
            });
            operator.start();
            operator.join(Duration.ofSeconds(20));

            assertThat(operator.isAlive())
                    .as("операция, ожидающая лока потока, всё ещё выполнялась бы здесь")
                    .isFalse();
            assertThat(validated.get())
                    .as("проверка тоже не ждёт занятый поток")
                    .isInstanceOf(FlowAdminOutcome.DocumentValid.class);
            assertThat(saved.get()).isInstanceOf(FlowAdminOutcome.ConfigurationSaved.class);
            assertThat(started.get()).isInstanceOf(FlowAdminOutcome.Started.class);
            assertThat(stopped.get())
                    .as("остановка нужна оператору именно тогда, когда поток занят")
                    .isInstanceOf(FlowAdminOutcome.Stopped.class);
        } finally {
            releaseLock.countDown();
            batch.join();
        }

        assertThat(ranUnderLock.get()).isTrue();
    }

    private static JsonNode document() {
        try {
            return MAPPER.readTree(DOCUMENT);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
