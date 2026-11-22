package org.tasksyncronizer.core.flowadmin;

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
 * Четвёртое названное исключение из D34, в одном ряду с сохранением
 * конфигурации, активацией, записью в реестр личностей и в словарь
 * перечислений: переименование не берёт advisory lock потока (FAPI-18).
 *
 * <p>Проверяется, а не только документируется, по той же причине, что и у
 * соседей: «взять лок и здесь тоже» выглядит приведением к единообразию, а
 * ущерб виден только отсюда. Лок держится на время целого задания, поэтому
 * переименование, взявшее его, ждало бы конца идущего цикла опроса — ровно в
 * тот момент, когда оператор разбирается с потоками и путается в них.
 */
class RenameTakesNoFlowLockTest extends AbstractFlowConfigPostgresTest {

    private DSLContext dsl;
    private FlowJobScheduler scheduler;
    private FlowLifecycleService flows;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        scheduler = FlowJobScheduler.create(dataSource(), new EnumMap<>(FlowJobKind.class));
        FlowConfigRepository configs = new FlowConfigRepository();
        flows = new FlowLifecycleService(
                dsl,
                configs,
                new FlowConfigService(dsl, configs, new FlowConfigValidator(
                        SectionSchemaRegistry.empty(), DeployedConnectors.unknown())),
                new FlowStateRepository(),
                new FlowConfigRevisionRepository(Clock.system(ZoneOffset.UTC)),
                new EntityPairRepository(),
                new FlowActivation(
                        dsl,
                        configs,
                        scheduler,
                        Connectors.of(Map.of("sferaTasks", InMemoryConnector.builder().build())),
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
    @DisplayName("FAPI-18.2: поток переименовывается, пока его пакет держит advisory lock")
    void aFlowIsRenamedWhileARunningBatchHoldsItsLock() throws Exception {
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

            String name = "busy-" + UUID.randomUUID();
            AtomicReference<FlowAdminOutcome> renamed = new AtomicReference<>();
            Thread operator = new Thread(() -> renamed.set(flows.rename(flowId, name)));
            operator.start();
            operator.join(Duration.ofSeconds(20));

            assertThat(operator.isAlive())
                    .as("переименование, ожидающее лока потока, всё ещё выполнялось бы здесь")
                    .isFalse();
            assertThat(renamed.get()).isInstanceOf(FlowAdminOutcome.Renamed.class);
        } finally {
            releaseLock.countDown();
            batch.join();
        }

        assertThat(ranUnderLock.get()).isTrue();
    }
}
